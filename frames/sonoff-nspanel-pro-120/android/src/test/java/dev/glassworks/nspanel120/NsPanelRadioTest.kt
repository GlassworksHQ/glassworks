package dev.glassworks.nspanel120

import dev.glassworks.frame.FrameRelease
import dev.glassworks.nspanel120.frame.NsPanelAgent
import dev.glassworks.nspanel120.frame.NsPanelFrame
import dev.glassworks.radio.MemoryAllowStore
import dev.glassworks.radio.RadioController
import dev.glassworks.radio.RadioDefinition
import dev.glassworks.radio.RadioMode
import dev.glassworks.radio.RadioPane
import dev.glassworks.radio.RunningRadio
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.SelectEntity
import dev.glassworks.pane.PaneContext
import dev.glassworks.platform.AppBuild
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [27], application = android.app.Application::class)
class NsPanelRadioTest {

    @Test fun oldBundlesKeepTheirTwoRoles() {
        assertEquals(setOf(RadioMode.OFF, RadioMode.ZIGBEE_TCP), NsPanelFrame.radioModes(2))
    }

    private fun props() = mutableMapOf(
        FrameRelease.ID_PROP to NsPanelFrame.ID,
        NsPanelAgent.SERVICE to "running",
        NsPanelAgent.VERSION to "3",
        NsPanelAgent.AGENT_SOURCE to "bundle 0.2.0",
        NsPanelAgent.RADIO_STATUS to "ok off",
    )

    @Test fun modeSwitchDoesNotRestartTheSupervisorAndCoordinatorStillBacksUp() {
        val map = props()
        val pub = Files.createTempDirectory("nspanel-radio-pub").toFile()
        val files = Files.createTempDirectory("nspanel-radio-files").toFile()
        val agent = NsPanelAgent(
            read = { map[it].orEmpty() },
            write = { k, v -> map[k] = v },
            bluetoothFile = File(pub, "bt"),
            bundleState = File(pub, "bundle"),
            ownerUid = { 0 },
        )
        var stored: String? = null
        var backupsTaken = 0
        val allow = MemoryAllowStore()
        val ctrl = RadioController(
            agent = agent,
            load = { stored },
            store = { stored = it },
            inline = true,
            panelIp = { "192.0.2.50" },
            filesDir = files,
            allow = allow,
            supportedModes = NsPanelFrame.radioModes(agent.version()),
            coordinatorBackup = {
                backupsTaken++
                """{"metadata":{"format":"zigpy/open-coordinator-backup","version":1}}"""
            },
        )
        ctrl.start()
        assertEquals(RadioMode.OFF, ctrl.mode)
        assertTrue(ctrl.helperInstalled())
        assertEquals("v3, running the bundle 0.2.0 agent", ctrl.helperStatusText())

        // A mode request alone never confirms a coordinator backup.
        var accepted = true
        ctrl.request(RadioMode.THREAD.label) { accepted = it }
        assertTrue(accepted)
        assertEquals("thread", map[NsPanelAgent.RADIO_MODE_PROP])
        val command = File(files, "radio/mode-command")
        ctrl.confirmBackup(RadioMode.THREAD) { assertTrue(it != null) }
        assertFalse(command.exists())
        map[NsPanelAgent.RADIO_STATUS] = "applying thread: confirm ZHA/Z2M backup in Settings"
        // The settings card reads that wait from the status and asks for the backup by itself (#2821); Cancel goes back to Off.
        ctrl.refresh()
        assertEquals(RadioMode.OFF, ctrl.switchedFrom)
        val waiting = dev.glassworks.radio.ui.RadioFollowUp.Facts(
            ctrl.mode, ctrl.statusText(), ctrl.helperShown(), ctrl.zigbeeStack, null, null, null, null, switchedFrom = ctrl.switchedFrom,
        )
        assertTrue(ctrl.statusText(), dev.glassworks.radio.ui.RadioFollowUp.backupWaiting(waiting))
        assertEquals(
            dev.glassworks.radio.ui.RadioFollowUp.Request.Backup(RadioMode.THREAD, RadioMode.OFF),
            dev.glassworks.radio.ui.RadioFollowUp.backupRequest(waiting),
        )
        // The card still shows the question but the agent has moved on. Read it again before changing modes.
        map[NsPanelAgent.RADIO_STATUS] = "applying thread: uploading firmware"
        ctrl.request(RadioMode.OFF.label, cancelBackupFor = RadioMode.THREAD) { accepted = it }
        assertFalse(accepted)
        assertEquals("thread", map[NsPanelAgent.RADIO_MODE_PROP])

        map[NsPanelAgent.RADIO_STATUS] = "applying thread: confirm ZHA/Z2M backup in Settings"
        ctrl.request(RadioMode.OFF.label, cancelBackupFor = RadioMode.THREAD) { accepted = it }
        assertTrue(accepted)
        assertEquals(RadioMode.OFF, ctrl.mode)
        assertEquals(null, ctrl.switchedFrom)

        ctrl.request(RadioMode.THREAD.label)
        ctrl.confirmBackup(RadioMode.THREAD) { assertTrue(it == null) }
        assertEquals("thread backup", command.readText().trim())
        // Manage confirmed, but the agent hasn't picked up the command yet.
        ctrl.request(RadioMode.OFF.label, cancelBackupFor = RadioMode.THREAD) { accepted = it }
        assertFalse(accepted)
        assertEquals("thread", map[NsPanelAgent.RADIO_MODE_PROP])
        ctrl.request(RadioMode.ZIGBEE_ROUTER.label)
        ctrl.routerJoin()
        assertEquals("zigbee_router join", command.readText().trim())
        ctrl.routerLeave()
        assertEquals("zigbee_router leave", command.readText().trim())

        // HA connects -> allow-list records its address.
        ctrl.homeAssistantConnected(InetAddress.getByName("192.0.2.10"))
        assertEquals("192.0.2.10", map[NsPanelAgent.RADIO_ALLOW_PROP])

        // Switching to Zigbee coordinator writes the mode prop without interrupting the agent.
        ctrl.request(RadioMode.ZIGBEE_TCP.label) { accepted = it }
        assertTrue(accepted)
        assertEquals("zigbee_tcp", map[NsPanelAgent.RADIO_MODE_PROP])
        assertFalse(map.containsKey("ctl.restart"))

        // Agent waits for the loopback backup -> app captures it and writes files/radio/zigbee-backup.json.
        map[NsPanelAgent.RADIO_STATUS] = "applying zigbee_tcp: waiting for a backup of SONOFF's Zigbee network (loopback only)"
        ctrl.refresh()
        assertEquals(1, backupsTaken)
        val backupFile = File(files, "radio/zigbee-backup.json")
        assertTrue(backupFile.isFile)
        assertTrue(backupFile.readText().contains("zigpy/open-coordinator-backup"))

        // Agent takes the backup, opens :6638 behind the firewall -> status shows ZHA path and firewall.
        backupFile.delete()
        map[NsPanelAgent.RADIO_STATUS] = "ok zigbee_tcp: EZSP on tcp:6638"
        map[NsPanelAgent.RADIO_ALLOWED] = "app 192.0.2.10"
        ctrl.refresh()
        assertTrue(ctrl.statusText(), ctrl.statusText().contains("socket://192.0.2.50:6638"))
        assertTrue(ctrl.statusText(), ctrl.statusText().contains("Home Assistant"))
        assertFalse(ctrl.statusText(), ctrl.statusText().contains("has no firewall"))
    }

    @Test fun nspanelPaneExposesFiveRolesWithoutS1FirmwareControls() {
        val map = props()
        val pub = Files.createTempDirectory("nspanel-pane-pub").toFile()
        val agent = NsPanelAgent(
            read = { map[it].orEmpty() },
            write = { k, v -> map[k] = v },
            bluetoothFile = File(pub, "bt"),
            bundleState = File(pub, "bundle"),
            ownerUid = { 0 },
        )
        val ctx = PaneContext(
            context = RuntimeEnvironment.getApplication(),
            prefs = { RuntimeEnvironment.getApplication().getSharedPreferences("test-$it", 0) },
            device = DeviceIdentity(
                name = "nspanel-test", friendlyName = "NSPanel Test", macAddress = "02:00:00:00:00:01",
                esphomeVersion = "1", compilationTime = "now", manufacturer = "SONOFF", model = "NSPanel Pro 120",
                voiceFeatures = 0,
            ),
            publishStates = {},
            emit = {},
            entitiesChanged = {},
            sendEvent = { _, _ -> },
            build = AppBuild("0.2.0", 200, debug = true),
        )
        val pane = RadioPane(ctx, RunningRadio(), { "192.0.2.50" }, agent, supportedModes = NsPanelFrame.radioModes(agent.version()))
        assertEquals(
            listOf("radio_mode", "radio_status", "radio_allowed_clients", "radio_connected", "radio_helper",
                "zigbee_router_join", "zigbee_router_leave", "thread_leave", "thread_join_ha", "thread_join", "thread_dataset"),
            pane.entities().map { it.objectId },
        )
        val modeSelect = pane.entities().first { it.objectId == "radio_mode" } as SelectEntity
        assertEquals(RadioMode.LABELS, ProtoMessage(modeSelect.info().toByteArray()).strings(6))

        val opts = RadioDefinition.channelOptions(NsPanelFrame.radioModes(agent.version()))
        assertEquals(listOf("off", "zigbee_tcp", "thread", "zigbee_router", "thread_router"), (0 until opts.length()).map { opts.getJSONObject(it).getString("id") })
    }
}
