package dev.glassworks.s1.base

import android.app.Application
import dev.glassworks.pane.EntityRegistry
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.PanelEvent
import dev.glassworks.platform.AppBuild
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.EventEntity
import dev.glassworks.s1.PanePrefs
import dev.glassworks.s1.frame.AqaraCloud
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WallBasePaneTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = PanePrefs(app).wallBase.apply { layout = "" }
    private val device = Executors.newSingleThreadScheduledExecutor()
    private var changes = 0
    private val sent = ArrayList<Pair<EventEntity, String>>()

    private fun newPane() = WallBasePane(
        PaneContext(
            app, PanePrefs(app)::paneFile,
            DeviceIdentity(
                name = "test", friendlyName = "Test", macAddress = "02:00:00:00:00:01", esphomeVersion = "x",
                compilationTime = "x", manufacturer = "x", model = "x", voiceFeatures = 0,
            ),
            publishStates = {}, emit = {}, entitiesChanged = { changes++ }, sendEvent = { e, t -> sent += e to t },
            build = AppBuild("1.0.0", 10000, debug = false),
        ),
        WallBase.Config(BaseBackend.LOCALSERVICE),
        device,
        AqaraCloud(),
    )

    private val pane = newPane()

    /** What the shell gives Home Assistant after the pane said its entities changed. */
    private fun shellList(): List<ApiEntity> = EntityRegistry(listOf(pane)).assemble(emptyList())

    @After fun tearDown() {
        pane.stop()
        device.shutdownNow()
    }

    private val twoChannels = BaseLayout(BaseKind.SWITCH, listOf(1, 2))

    @Test fun withNoBaseOnlyTheBaseSensorAndTheCloudEntitiesExist() {
        assertEquals(listOf("block_aqara_cloud", "aqara_cloud", "base"), shellList().map { it.objectId })
    }

    @Test fun theCloudIsOnTheDevicePageNotTheWallBases() {
        // Maintainer 2026-11-15: Block Aqara cloud and the daemon moved to the S1's Device page; Home Assistant keeps both entities.
        val def = WallBaseDefinition(PanePrefs(app).paneFile("wall-base"))
        fun inHa() = dev.glassworks.pane.paneSections(listOf(def)) { pane }.single().items.filterIsInstance<dev.glassworks.pane.SettingsItem.States>().flatMap { it.rows() }.map { it.name }
        assertTrue("no base: nothing else to list", "Block Aqara cloud" !in inHa() && "Aqara cloud daemon" !in inHa())
        pane.tracker.apply(mapOf(BaseRes.DOCK_CLASS to 0x0100F110, BaseRes.CHANNEL_COUNT to 2, BaseRes.RELAY_MASK to 3), 0)
        pane.baseListener.onLayout(pane.tracker.current()!!)
        assertEquals("a mounted base's own are its tiles and cards", emptyList<String>(), inHa())
        assertTrue("still in Home Assistant", pane.entities().map { it.objectId }.containsAll(WallBaseDefinition.CLOUD_ENTITIES))
    }

    @Test fun theCloudStaysOffTheWallBasePageWhileThePaneIsOff() {
        // CodeRabbit on #303: the off page listed every entity, the cloud's too.
        val def = WallBaseDefinition(PanePrefs(app).paneFile("wall-base"))
        val sw = def.switch!!
        sw.on = false
        try {
            val names = dev.glassworks.pane.paneSections(listOf(def)) { pane }.single().items
                .filterIsInstance<dev.glassworks.pane.SettingsItem.States>().flatMap { it.rows() }.map { it.name }
            assertTrue("the base's own still listed: $names", "Base" in names)
            assertTrue(names.toString(), "Block Aqara cloud" !in names && "Aqara cloud daemon" !in names)
        } finally {
            sw.on = sw.default
        }
    }

    @Test fun aNewLayoutAsksTheShellToRebuildWithItsEntities() {
        pane.baseListener.onLayout(twoChannels)

        assertEquals(1, changes)
        assertEquals(
            listOf(
                "block_aqara_cloud", "aqara_cloud", "base", "base_firmware", "base_relay_1", "base_relay_2",
                "base_power", "base_energy", "base_protection", "base_button_1", "base_button_2",
                "base_relay_1_name", "base_relay_2_name",
            ),
            shellList().map { it.objectId },
        )
        assertEquals(twoChannels, BaseLayout.decode(prefs.layout))
    }

    @Test fun aRelaysNameComesFromHomeAssistantOrTheSettingsAndStaysOnThePanel() {
        pane.baseListener.onLayout(twoChannels)
        pane.tracker.apply(mapOf(BaseRes.DOCK_CLASS to 0x0100F110, BaseRes.CHANNEL_COUNT to 2, BaseRes.RELAY_MASK to 3), 0)
        val entity = shellList().single { it.objectId == "base_relay_1_name" }
        fun fromHomeAssistant(name: String) = entity.command(dev.glassworks.esphome.ProtoMessage(
            dev.glassworks.esphome.ProtoWriter().fixed32(1, entity.key, true).string(2, name).toByteArray()))
        fun names(p: WallBasePane = pane) = p.localRelays.map { it.name() }
        try {
            assertEquals(listOf(null, null), names())
            fromHomeAssistant(" Kitchen\n lights ")
            assertEquals(listOf("Kitchen lights", null), names())
            assertEquals("Kitchen lights", entity.shownState())
            assertTrue("the entity Home Assistant knows keeps its name", shellList().any { it.name == "Base relay 1" })

            val section = WallBaseDefinition(PanePrefs(app).paneFile("wall-base")).settings(pane).single()
            val (_, field) = dev.glassworks.pane.SettingsChange.changeable(section).single { it.first == "Relay names/Relay 2" }
            (field as dev.glassworks.pane.SettingsItem.Text).save("Hall") { assertEquals(null, it) }
            assertEquals(listOf("Kitchen lights", "Hall"), names())

            val restarted = newPane()
            restarted.tracker.apply(mapOf(BaseRes.DOCK_CLASS to 0x0100F110, BaseRes.CHANNEL_COUNT to 2, BaseRes.RELAY_MASK to 3), 0)
            try { assertEquals("after a restart, with nobody to ask", listOf("Kitchen lights", "Hall"), names(restarted)) } finally { restarted.stop() }

            fromHomeAssistant("")
            assertEquals("blank is its number again", listOf(null, "Hall"), names())
        } finally {
            (1..2).forEach { prefs.setRelayName(it, "") }
        }
    }

    @Test fun aButtonPressFiresTheEventEntityHomeAssistantHas() {
        pane.baseListener.onLayout(twoChannels)
        val listed = shellList()

        pane.baseListener.onButton(2, "double")

        assertEquals(1, sent.size)
        assertSame(listed.first { it.objectId == "base_button_2" }, sent[0].first)
        assertEquals("double", sent[0].second)
    }

    @Test fun aButtonWithoutAnEventEntityFiresNothing() {
        pane.baseListener.onButton(1, "single")
        pane.baseListener.onLayout(BaseLayout(BaseKind.SWITCH, listOf(1)))
        pane.baseListener.onButton(3, "single")
        assertTrue(sent.isEmpty())
    }

    @Test fun theSavedLayoutIsWhatAFreshPaneStartsWith() {
        prefs.layout = twoChannels.encode()
        val restarted = newPane()
        try {
            assertTrue(restarted.entities().any { it.objectId == "base_relay_2" })
        } finally {
            restarted.stop()
        }
    }

    /** init's ha_master as the pane sees it: `getprop init.svc.ha_master` and `setprop ctl.start|ctl.stop`. */
    private class FakeInit(var state: String = "running") {
        val cloud = AqaraCloud { cmd ->
            when {
                cmd[0] == "getprop" -> state
                cmd[1] == "ctl.start" -> { state = "running"; "" }
                else -> { state = "stopped"; "" }
            }
        }
    }

    private fun paneWith(config: WallBase.Config, init: FakeInit) = WallBasePane(
        PaneContext(
            app, PanePrefs(app)::paneFile,
            DeviceIdentity(
                name = "test", friendlyName = "Test", macAddress = "02:00:00:00:00:01", esphomeVersion = "x",
                compilationTime = "x", manufacturer = "x", model = "x", voiceFeatures = 0,
            ),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        ),
        config, device, init.cloud,
    )

    /** What the shell does when the switch changes: the pane started or stopped, then it hears its own key. */
    private fun turn(p: WallBasePane, on: Boolean) {
        switch.on = on
        if (on) p.start() else p.stop()
        p.onEvent(PanelEvent.SettingChanged(WallBasePrefs.KEY_ENABLED))
        device.submit {}.get(5, TimeUnit.SECONDS)
    }

    /** #210 review: a backend and transport chosen while the base is off are the ones it starts with. */
    @Test fun aBackendChosenWhileOffIsTheOneItStartsWith() {
        val p = paneWith(WallBase.Config(BaseBackend.LOCALSERVICE), FakeInit())
        try {
            p.start()
            turn(p, false)
            prefs.backend = "uart"
            prefs.transport = "tcp:127.0.0.1:1" // the emulator's, nothing listening: the link only retries
            p.onEvent(PanelEvent.SettingChanged(WallBasePrefs.KEY_BACKEND))
            p.onEvent(PanelEvent.SettingChanged(WallBasePrefs.KEY_TRANSPORT))
            device.submit {}.get(5, TimeUnit.SECONDS)
            turn(p, true)
            assertEquals(BaseBackend.UART to "tcp:127.0.0.1:1", p.config.backend to p.config.transport)
        } finally {
            p.stop()
            switch.on = true
            prefs.backend = "auto"
            prefs.transport = ""
        }
    }

    private fun turnedOffAfterUart(blocked: Boolean): String {
        val init = FakeInit()
        prefs.blockAqaraCloud = blocked
        // The emulator's transport, nothing listening: the link only retries.
        val p = paneWith(WallBase.Config(BaseBackend.UART, "tcp:127.0.0.1:1"), init)
        try {
            p.start()
            assertEquals("the UART link owns the port: ha_master stopped", "stopped", init.state)
            // What the shell does when the switch goes off: the pane stopped, then it hears its own key.
            switch.on = false
            p.stop()
            p.onEvent(PanelEvent.SettingChanged(WallBasePrefs.KEY_ENABLED))
            device.submit {}.get(5, TimeUnit.SECONDS)
            return init.state
        } finally {
            p.stop()
            switch.on = true
        }
    }

    private val switch get() = WallBaseDefinition(PanePrefs(app).paneFile("wall-base")).switch

    @Test fun turnedOffItLetsAqarasDaemonHaveThePortAgain() = assertEquals("running", turnedOffAfterUart(blocked = false))

    @Test fun turnedOffItKeepsAqarasDaemonBlocked() = assertEquals("stopped", turnedOffAfterUart(blocked = true))
}
