package dev.glassworks.device

import android.app.Application
import dev.glassworks.Glassworks
import dev.glassworks.PanelExtensions
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.UpdateEntity
import dev.glassworks.pane.Pane
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.VoiceMicrophone
import dev.glassworks.platform.AppBuild
import dev.glassworks.update.GithubRelease
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.frame.AqaraS1Plus
import java.net.InetAddress

/** The device runs the panes the app builds from its [DeviceHost], and hands back what they left with it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DeviceHostTest {
    private val app = RuntimeEnvironment.getApplication()
    private val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
    private val exec = ManualExecutor()
    private val heard = ArrayList<String>()
    private var host: DeviceHost? = null

    /** A pane with only an id. Anonymous, so PaneCatalogTest's scan of the app's panes skips it. */
    private fun named(id: String): Pane = object : Pane { override val id = id }

    private val device = PanelDevice(
        app, runtime,
        buildPanes = { h ->
            host = h
            h.cancelVoice = { heard += "cancel" }
            h.onStop { heard += "stopped" }
            listOf(named("one"), named("camera"), named("two"))
        },
        onApiHello = { _, _ -> }, exec = exec, mdns = RecordingMdns(), apiPort = 0, apiBindAddress = InetAddress.getLoopbackAddress(),
    )

    @After fun tearDown() { runCatching { device.stop() } }

    @Test fun theDeviceRunsTheAppsPanesInOrderWithoutTheOnesTheFrameCantRun() {
        device.start()
        exec.runDue()
        assertTrue("the S1 has no camera", "camera" in host!!.cantRun)
        assertEquals(listOf("one", "two"), device.paneList().map { it.id })
        assertEquals(listOf("one", "two"), runtime.panes.map { it.id })
    }

    @Test fun overlappingStartsGiveEachExtensionHostItsOwnMicrophone() {
        fun voice() = object : Pane, VoiceMicrophone {
            override val id = "voice"
            override fun yieldMicrophone() = true
            override fun resumeMicrophone() {}
        }
        val first = voice()
        val second = voice()
        val identity = DeviceIdentity(
            name = "panel", friendlyName = "Panel", macAddress = "", esphomeVersion = "test",
            compilationTime = "test", manufacturer = "Example", model = "Panel", voiceFeatures = 0,
        )
        val received = mutableListOf<VoiceMicrophone?>()
        lateinit var replacement: PanelDevice
        val shared = object : Glassworks by runtime {
            override var panes: List<Pane>
                get() = runtime.panes
                set(value) {
                    runtime.panes = value
                    // Pause the first start at publication so the replacement finishes before it resumes.
                    if (value.singleOrNull() === first) replacement.initEntities(identity)
                }
            override val extensions = object : PanelExtensions by requireNotNull(runtime.extensions) {
                override fun panes(context: PaneContext, identity: () -> DeviceIdentity, voice: VoiceMicrophone?, homeAssistant: HomeAssistantLink): List<Pane> {
                    received += voice
                    return emptyList()
                }
            }
        }
        val original = PanelDevice(app, shared, { listOf(first) })
        replacement = PanelDevice(app, shared, { listOf(second) })
        try {
            original.initEntities(identity)
            assertEquals(listOf(second), shared.panes)
            assertEquals(listOf(second, first), received)
        } finally {
            original.stop()
            replacement.stop()
        }
    }

    /** The installed shards' update entities (#4415) are the panel's own, and their link ends with the device. */
    @Test fun theExtensionsUpdatesAreAmongTheEntitiesUntilTheDeviceStops() {
        var stopped = 0
        var given: PanelExtensions.UpdatesLink? = null
        val entity = UpdateEntity("update_shard_chime", "Chime update", get = { null }, onCommand = {})
        val shared = object : Glassworks by runtime {
            override val extensions = object : PanelExtensions by requireNotNull(runtime.extensions) {
                override fun updates(context: android.content.Context, link: PanelExtensions.UpdatesLink) = object : PanelExtensions.Updates {
                    init { given = link }
                    override fun entities() = listOf(entity)
                    override fun listed(releases: List<GithubRelease>) = Unit
                    override fun stop() { stopped++ }
                }
            }
        }
        val own = PanelDevice(app, shared, { emptyList() }, onApiHello = { _, _ -> }, exec = exec, mdns = RecordingMdns(), apiPort = 0,
            apiBindAddress = InetAddress.getLoopbackAddress())
        own.start()
        exec.runDue()
        assertTrue(entity in own.entityList())
        assertEquals("nothing is updating", false, given!!.busy())
        own.stop()
        assertEquals(1, stopped)
    }

    @Test fun cancellingVoiceRunsWhatThePanesLeftOnTheDevicesThread() {
        device.start()
        exec.runDue()
        device.cancelVoice()
        assertEquals("not before the device's thread runs it", emptyList<String>(), heard)
        exec.runDue()
        assertEquals(listOf("cancel"), heard)
    }

    @Test fun stoppingTheDeviceRunsWhatThePanesLeftForIt() {
        device.start()
        exec.runDue()
        device.stop()
        assertEquals(listOf("stopped"), heard)
        assertEquals(emptyList<Pane>(), runtime.panes)
    }
}
