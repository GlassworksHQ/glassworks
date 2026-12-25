package dev.glassworks.manage

import android.app.Application
import dev.glassworks.pane.PaneState
import dev.glassworks.platform.AppBuild
import dev.glassworks.pane.keyed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import dev.glassworks.s1.KioskApp
import dev.glassworks.KioskPrefs
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.HttpPoster
import dev.glassworks.auth.SignInServer
import dev.glassworks.s1.frame.AqaraS1Plus
import dev.glassworks.s1.manage.S1Manage

/**
 * #33 on #67: the S1's Manage page reads each pane's name and on/off from the sections the panel's menu
 * draws (`paneSections`), so a pane turned off on the panel, in Home Assistant or with adb reads Off, and
 * its page has its on/off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@org.robolectric.annotation.LooperMode(org.robolectric.annotation.LooperMode.Mode.PAUSED)
class ManagePaneSwitchesTest {
    private val app = RuntimeEnvironment.getApplication()
    private val runtime = KioskApp.runtime(AqaraS1Plus(), build = AppBuild("1.0.0", 10000, debug = false))
    private val prefs = KioskPrefs(app)
    private val tokens = HaTokenClient(object : HttpPoster {
        override fun postForm(url: String, body: String) = 0 to ""
        override fun get(url: String, maxBytes: Int) = 0 to ""
    })
    private val manage = S1Manage(app, runtime, SignInServer(0, { null }, tokens, { _, _ -> }), tokens, prefs)

    @Test fun everySwitchedPaneReadsItsSwitch() {
        val cantRun = HashSet<String>()
        for (d in runtime.paneDefinitions(app)) {
            val sw = d.switch ?: continue
            for (on in listOf(true, false)) {
                sw.on = on
                val s = manage.status()
                val row = s.panes.single { it.id == d.id }
                assertEquals(d.id, sw.title, row.title)
                val section = s.sections.single { it.id == row.sectionId }
                // A pane that can't run on this device (the Bluetooth proxy under Robolectric: no adapter) reads
                // Can't run while on; off still wins (paneRow).
                val expected = when {
                    !on -> PaneState.Kind.OFF
                    section.unavailable() != null -> PaneState.Kind.CANT_RUN.also { cantRun += d.id }
                    else -> PaneState.Kind.RUNNING
                }
                assertEquals("${d.id} on=$on", expected, row.state.kind)
                assertNotNull("${d.id}'s page has its on/off", section.master)
                assertEquals(on, section.master!!.value())
            }
            sw.on = sw.default
        }
        // Only the Bluetooth proxy lacks its hardware here; any other pane reading Can't run is a regression.
        assertEquals(setOf("bluetooth-proxy"), cantRun)
    }

    /** The diagnostics file lists a sign-in as set or not; its password is shown on request only, never here (#252). */
    @Test fun diagnosticsNeverListASignInsPassword() {
        val item = dev.glassworks.pane.SettingsItem.SignIn("Sign-in", { true }, { "viewer" }) { _, d -> d(null) }
        val lines = manage.itemLines(listOf(dev.glassworks.pane.SettingsItem.Group("ONVIF stream", listOf(item))))
        assertEquals(listOf("ONVIF stream:", "  Sign-in: Set"), lines)
    }

    /** #299 verifier: who the dashboard is signed in as stays on the screens; the file says whether it is set. */
    @Test fun diagnosticsNeverNameTheDashboardsAccount() {
        val item = dev.glassworks.pane.SettingsItem.Info({ dev.glassworks.settings.CoreSettings.ACCOUNT_TITLE }, { "Signed in as Made-up Person" })
        assertEquals(listOf("Dashboard sign-in: set"), manage.itemLines(listOf(item)))
    }

    /** #660: the Wi-Fi row names networks on the screens; the file says only whether a change is under way or failed. */
    @Test fun diagnosticsNeverNameAWifiNetwork() {
        fun item(open: Boolean, problem: Boolean) = dev.glassworks.pane.SettingsItem.Wifi("Wi-Fi", { "Back on Brightside Home" }, "", "Change",
            problem = { problem }, nearby = { listOf("Garden Shed") }, open = { open }) { _, _, d -> d(null) }
        assertEquals(listOf("Wi-Fi: idle", "Wi-Fi: changing", "Wi-Fi: idle, failed"),
            manage.itemLines(listOf(item(open = true, problem = false), item(open = false, problem = false), item(open = true, problem = true))))
    }

    @Test fun diagnosticsCountTheSavedNetworksWithoutTheirNames() {
        val saved = dev.glassworks.pane.SettingsItem.Group("Other saved networks", listOf(
            dev.glassworks.pane.SettingsItem.Action("Garden Shed", { "" }, "Forget") { it(null) })).keyed(dev.glassworks.settings.WifiSettings.SAVED)
        assertEquals(listOf("Other saved networks: 1"), manage.itemLines(listOf(saved)))
    }

    /** The Overview's tile names the network; the file people post doesn't. */
    @Test fun diagnosticsNeverNameTheNetworkThePanelIsOn() {
        val tile = AppManage.wifiTile(dev.glassworks.platform.WifiLink("Brightside Home", -52, 144, "192.0.2.40"))
        assertEquals("Brightside Home", tile.value)
        assertEquals("Wi-Fi: Connected (−52 dBm · 192.0.2.40)", AppManage.tileLine(tile))
        assertEquals("Memory: 1.5 of 4 GB (Free)", AppManage.tileLine(Tile("Memory", "1.5 of 4 GB", "Free", null)))
    }

    /** About's star line is an ask, not a setting: the diagnostics file leaves it out (its address would break the indent). */
    @Test fun diagnosticsLeaveOutTheStarLine() {
        val cs = dev.glassworks.settings.CoreSettings
        val item = dev.glassworks.pane.SettingsItem.Info({ cs.STAR_TITLE }, { "${cs.STAR_DETAIL}\n${cs.STAR_ADDRESS}" })
        assertEquals(emptyList<String>(), manage.itemLines(listOf(item)))
    }

    @Test fun thePanesTheManagePageLists() {
        val ids = manage.status().panes.map { it.id }
        assertTrue(ids.toString(), ids.containsAll(listOf("assist", "sendspin", "radio", "wall-base", "time-zone", "diagnostics")))
    }

    @Test fun aPanelSetUpWithoutHaCredentialsStillCountsAsSetUp() {
        assertFalse("a new panel: / is the QR sign-in", manage.setUp())
        // Home Assistant added the panel; it signed in on its own screen, so it holds no HA credentials.
        prefs.haSeen = true
        assertTrue(manage.setUp())
        prefs.haSeen = false
        prefs.haSetupSkipped = true
        assertTrue(manage.setUp())
    }

    @Test fun restartWaitsSoThePageReachesTheBrowserFirst() {
        val sent = ArrayList<android.content.Intent>()
        runtime.commandSink = { sent += it }
        assertNull(manage.actions.restartApp())
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(S1Manage.ACTION_DELAY_MS - 100))
        assertTrue("not yet: the answer is still on its way", sent.isEmpty())
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
        assertTrue(sent.single().getBooleanExtra("restart", false))
    }
}
