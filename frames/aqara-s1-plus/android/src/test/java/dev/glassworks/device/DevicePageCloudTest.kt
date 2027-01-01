package dev.glassworks.device

import android.app.Application
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import dev.glassworks.s1.KioskApp
import dev.glassworks.s1.PanePrefs
import dev.glassworks.s1.base.BaseBackend
import dev.glassworks.s1.base.CloudStatus
import dev.glassworks.s1.frame.AqaraCloud
import dev.glassworks.s1.frame.AqaraS1Plus
import java.net.InetAddress

/**
 * #303 verifier: Block Aqara cloud saved from the S1's Device page reaches Aqara's daemon, through the
 * device's pref listener and the wall base pane, as it did from the pane's Home Assistant switch.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DevicePageCloudTest {
    private val app = RuntimeEnvironment.getApplication()
    private val exec = ManualExecutor()

    /** init as the daemon's controls see it: getprop answers the state, setprop ctl.start/ctl.stop change it. */
    private var daemon = "running"
    private val controls = ArrayList<String>()
    /** The frame agent's switch, persist.glassworks.aqara_block, as the app last set it. */
    private var block = ""
    private val cloud = AqaraCloud(run = { cmd ->
        when {
            cmd == listOf("getprop", AqaraCloud.BLOCK_PROP) -> block
            cmd.size == 3 && cmd[0] == "setprop" && cmd[1] == AqaraCloud.BLOCK_PROP -> { block = cmd[2]; "" }
            cmd.first() == "getprop" -> daemon
            cmd == listOf("setprop", "ctl.start", "ha_master") -> { controls += "start"; daemon = "running"; "" }
            cmd == listOf("setprop", "ctl.stop", "ha_master") -> { controls += "stop"; daemon = "stopped"; "" }
            else -> ""
        }
    })
    private val runtime = KioskApp.runtime(AqaraS1Plus(cloud), build = AppBuild("1.0.0", 10000, debug = false))
    private lateinit var device: PanelDevice

    @Before fun setUp() {
        val prefs = PanePrefs(app)
        for (id in listOf("assist", "sendspin")) runtime.paneDefinitions(app).single { it.id == id }.switch!!.on = false
        prefs.wallBase.backend = BaseBackend.LOCALSERVICE.pref // no base port to open; no base attached
        prefs.wallBase.layout = ""
        prefs.wallBase.blockAqaraCloud = true
        device = PanelDevice(app, runtime, runtime::devicePanes, onApiHello = { _, _ -> }, exec = exec, mdns = RecordingMdns(),
            apiPort = 0, apiBindAddress = InetAddress.getLoopbackAddress())
        device.start()
        exec.runDue()
        daemon = "stopped"
        controls.clear()
    }

    @After fun tearDown() = device.stop()

    private fun saveFromTheDevicePage(on: Boolean) {
        val page = runtime.frame.deviceSection(app, runtime::runningPane)!!
        val sw = page.items.filterIsInstance<SettingsItem.Switch>().single { it.title == "Block Aqara cloud" }
        var answer: String? = "none yet"
        sw.save(on) { answer = it }
        assertEquals(null, answer)
        ShadowLooper.idleMainLooper()
        exec.runDue()
    }

    @Test fun blockingOffStartsTheDaemonAndOnStopsIt() {
        saveFromTheDevicePage(false)
        assertEquals("unblocked: ha_master may run (LocalService backend)", listOf("start"), controls)
        assertEquals("running", daemon)
        saveFromTheDevicePage(true)
        assertEquals("blocked with no base: ha_master stops", listOf("start", "stop"), controls)
        assertEquals("stopped", daemon)
    }

    @Test fun blockingAlsoTellsTheFrameAgentToKeepAqaraOffTheInternet() {
        saveFromTheDevicePage(false)
        assertEquals("off", block)
        saveFromTheDevicePage(true)
        assertEquals("on", block)
    }

    /** The row speaks the panel's language; Home Assistant keeps the English that automations may compare (#4470). */
    @Test fun theDaemonsRowIsInThePanelsLanguage() {
        saveFromTheDevicePage(false)
        saveFromTheDevicePage(true)
        fun pane(id: String) = device.paneList().firstOrNull { it.id == id }
        fun row() = runtime.frame.deviceSection(app, ::pane)!!.items.filterIsInstance<SettingsItem.Info>()
            .single { it.title() == dev.glassworks.s1.frame.S1Device.DAEMON_TITLE }.detail()
        try {
            Language.setProfile("en")
            assertEquals("Blocked", row())
            Language.setProfile("de")
            assertEquals("Blockiert", row())
            assertEquals("blocked", pane("wall-base")!!.entities().single { it.objectId == "aqara_cloud" }.shownState())
        } finally {
            Language.reset()
        }
    }

    @Test fun everyStatusHasWordsThatStartWithACapital() {
        val all = with(CloudStatus) { listOf(RUNNING, STOPPED, BLOCKED, NEEDED, PORT_TAKEN, error("stopped"), error("")) }
        try {
            Language.setProfile("en")
            assertEquals(all.map { it.replaceFirstChar(Char::uppercaseChar) }, all.map(CloudStatus::inWords))
            assertEquals("Error (stopped)", CloudStatus.inWords(CloudStatus.error("stopped")))
            assertEquals("Error (unknown)", CloudStatus.inWords(CloudStatus.error("")))
            Language.setProfile("pl")
            for (s in all) assertNotEquals(s, CloudStatus.inWords(s))
            assertEquals("Błąd (zatrzymany)", CloudStatus.inWords(CloudStatus.error("stopped")))
            assertEquals("a word we don't know stays English", "Restarting", CloudStatus.inWords("restarting"))
        } finally {
            Language.reset()
        }
    }
}
