package dev.glassworks.nspanel120

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import dev.glassworks.GlassworksRuntime
import dev.glassworks.frame.GenericAndroid
import dev.glassworks.frame.NoAgent
import dev.glassworks.frame.Orientation
import dev.glassworks.manage.AdbComputers
import dev.glassworks.manage.AdbKey
import dev.glassworks.manage.AgentAdbComputers
import dev.glassworks.manage.NetworkAdb
import dev.glassworks.nspanel120.frame.NsPanelAgent
import dev.glassworks.nspanel120.frame.NsPanelFrame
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
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.concurrent.thread
import kotlin.random.Random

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

    @Test fun manageWiresRootDiagnosticsLogSourcesUsbAndNetworkAdb() {
        val pub = Files.createTempDirectory("nspanel-manage-pub").toFile()
        val manageDir = Files.createTempDirectory("nspanel-manage-dir").toFile()
        val props = mutableMapOf(
            "ro.glassworks.frame.id" to NsPanelFrame.ID,
            "ro.glassworks.frame.version" to "0.2.0",
            NsPanelAgent.VERSION to "2",
            NsPanelAgent.AGENT_SOURCE to "boot",
            NsPanelAgent.ADB_STATUS to "ok",
            NsPanelAgent.ADB_AUTH to "on",
            NsPanelAgent.ADB_NETWORK to "off",
            "ro.adb.secure" to "1",
            "service.adb.tcp.port" to "-1",
            NsPanelAgent.PORTAL_STATUS to "off",
            NsPanelAgent.HOTSPOT_NAME_STATUS to "glassworks",
            NsPanelAgent.STATUS to "ok Etc/UTC",
            NsPanelAgent.UPDATE_VERSION to "1",
            NsPanelAgent.BUNDLE_STATE_PROP to "ok 0.2.0",
            NsPanelAgent.COMPILE_STATUS to "ok: speed-profile",
            NsPanelAgent.RADIO_MODE_PROP to "off",
            NsPanelAgent.RADIO_STATUS to "ok off",
        )
        val own = NsPanelParts.manage(prop = { props[it].orEmpty() }, pubDir = pub)

        val diag = buildString { own.diagnostics(this) }
        assertTrue(diag.contains("Root side:"))
        for ((k, v) in props) assertTrue("missing $k = $v in:\n$diag", diag.contains("  $k = $v"))

        assertEquals("Radio", own.logSource("Glassworks.Radio"))
        assertEquals("Time zone", own.logSource("Glassworks.TimeZone"))
        assertNull(own.logSource("Glassworks.Other"))

        val events = mutableListOf<String>()
        val usb = own.usb!!.invoke(app, manageDir) { events += it } as AgentAdbComputers
        assertNull(usb.notice())
        props[NsPanelAgent.ADB_STATUS] = ""
        assertEquals(AgentAdbComputers.AGENT_MISSING, usb.notice())
        props[NsPanelAgent.ADB_STATUS] = "ok"
        props[NsPanelAgent.ADB_AUTH] = "on after a restart"
        assertEquals(AgentAdbComputers.AUTH_AFTER_RESTART, usb.notice())
        props[NsPanelAgent.ADB_AUTH] = "on"

        val installer = fakeAdbKey(1, "kiln@test")
        val laptop = fakeAdbKey(2, "laptop@test")
        val guest = fakeAdbKey(3, "guest@test")
        val nowSec = System.currentTimeMillis() / 1000
        File(pub, "adb-keys").writeText("installer ${installer.fingerprint} ${installer.base64} ${installer.name}\n")
        File(pub, "adb-asking").writeText("$nowSec ${laptop.fingerprint} ${laptop.base64} ${laptop.name}\n")
        File(pub, "adb-net").writeText("off 0 none 0 0\n")

        assertEquals(laptop.fingerprint, usb.asking()?.fingerprint)
        assertEquals(listOf(installer.fingerprint), usb.list().map { it.key.fingerprint })
        assertTrue(usb.list().single().installer)
        assertEquals(NetworkAdb.State.Off, usb.networkAdb.state())

        val requestFile = File(app.filesDir, AgentAdbComputers.REQUEST)
        val seenRequests = mutableListOf<String>()
        fun answerNext(reply: String): Thread = thread(isDaemon = true) {
            val deadline = System.currentTimeMillis() + 5_000
            while (!requestFile.isFile && System.currentTimeMillis() < deadline) Thread.sleep(10)
            val line = requestFile.readText().trim()
            requestFile.delete()
            seenRequests += line
            val id = line.substringBefore(' ')
            File(pub, "adb-result").writeText("$id $reply\n")
        }

        val t1 = answerNext("ok allowed")
        assertEquals(AdbComputers.Allowed.FROM_NOW_ON, usb.allowAsking(laptop.fingerprint, remember = true, who = "Admin"))
        t1.join(5_000)
        assertTrue(seenRequests.last().endsWith(" allow ${laptop.fingerprint}"))

        File(pub, "adb-asking").writeText("$nowSec ${guest.fingerprint} ${guest.base64} ${guest.name}\n")
        val t2 = answerNext("ok once")
        assertEquals(AdbComputers.Allowed.ONCE, usb.allowAsking(guest.fingerprint, remember = false, who = "Admin"))
        t2.join(5_000)
        assertTrue(seenRequests.last().endsWith(" once ${guest.fingerprint}"))

        val t3 = answerNext("ok removed")
        assertEquals(AdbComputers.Removed.DONE, usb.remove(installer.fingerprint, who = "Admin"))
        t3.join(5_000)
        assertTrue(seenRequests.last().endsWith(" remove ${installer.fingerprint}"))

        // Opt-in Network ADB (port 5556): enable 30m -> active state -> disable
        val t4 = answerNext("ok enabled 5556 1800")
        assertEquals(NetworkAdb.Outcome.ENABLED, usb.networkAdb.enable(NetworkAdb.Duration.MIN_30, who = "Admin"))
        t4.join(5_000)
        assertTrue(seenRequests.last().endsWith(" net-on 1800"))

        File(pub, "adb-net").writeText("on 5556 forever 0 0\n")
        assertEquals(NetworkAdb.State.Active(5556, null, null), usb.networkAdb.state())

        val t5 = answerNext("ok disabled")
        assertEquals(NetworkAdb.Outcome.DISABLED, usb.networkAdb.disable(who = "Admin"))
        t5.join(5_000)
        assertTrue(seenRequests.last().endsWith(" net-off"))
    }

    @Test fun proximityPresenceTreatsZeroAsFarAndOneAsNear() {
        val sm = app.getSystemService(android.content.Context.SENSOR_SERVICE) as android.hardware.SensorManager
        val sensor = org.robolectric.shadows.ShadowSensor.newInstance(android.hardware.Sensor.TYPE_PROXIMITY).also {
            org.robolectric.Shadows.shadowOf(it).setMaximumRange(9f)
            org.robolectric.Shadows.shadowOf(sm).addSensor(it)
        }
        val frame = NsPanelFrame(bootScaleFloor = 1.5f)
        val seen = mutableListOf<Pair<Boolean, Float>>()
        frame.presence.start(app) { near, raw -> seen += near to raw }
        fun send(v: Float) = org.robolectric.Shadows.shadowOf(sm).sendSensorEventToListeners(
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

    /** #5333, as the shared panel wiring ([dev.glassworks.panel.PanelParts], the Shelly displays' too) has it. */
    @Test fun theWakeWordDismissesAFinishedTimerOnce() {
        val build = AppBuild("1.0.0", 10000, debug = false)
        val runtime = GlassworksRuntime(NsPanelApp.frame(app, "px30_evb", "NSPanel120P_3.7.0"), build, panelEngine(build), NsPanelParts(), releases = NsPanelApp.RELEASES)
        val exec = java.util.concurrent.Executors.newSingleThreadScheduledExecutor()
        val mdns = object : dev.glassworks.device.MdnsAdvertiser {
            override fun start(identity: dev.glassworks.esphome.DeviceIdentity, port: Int, encrypted: Boolean, provisionable: Boolean) {}
            override fun stop() {}
        }
        dev.glassworks.KioskPrefs(app).deviceMac = "02:00:00:A1:B2:C3"
        val device = dev.glassworks.device.PanelDevice(app, runtime, runtime::devicePanes, onApiHello = { _, _ -> }, exec = exec, mdns = mdns,
            apiPort = 0, apiBindAddress = java.net.InetAddress.getLoopbackAddress())
        try {
            device.startInternal()
            val timers = runtime.panes.single { it.id == "timers" }
            val assist = runtime.panes.filterIsInstance<dev.glassworks.assist.AssistPane>().single()
            assertEquals("one wake word until a second is measured here (#5422)", 1, assist.maxWakeWords)
            dev.glassworks.TimerBoard.reset()
            try {
                timers.onEvent(dev.glassworks.pane.PanelEvent.TimerFinished("Pasta"))
                assertTrue(assist.wakeWordTaken())
                assertTrue(dev.glassworks.TimerBoard.done.isEmpty())
                assertFalse("the next one is Assist's", assist.wakeWordTaken())
            } finally {
                dev.glassworks.TimerBoard.reset()
            }
        } finally {
            device.stop()
            exec.shutdownNow()
        }
    }
}
