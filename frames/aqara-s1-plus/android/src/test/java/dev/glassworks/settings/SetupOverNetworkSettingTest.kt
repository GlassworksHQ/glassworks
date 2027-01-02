package dev.glassworks.settings

import android.app.Application
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import dev.glassworks.manage.answer
import dev.glassworks.KioskPrefs

/**
 * "Allow setup over the network" in the panel's own settings (#34): the third way to open pairing again once
 * Home Assistant has the panel, beside the HA button and Kiln over USB. The Manage page draws the same item.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SetupOverNetworkSettingTest {
    private val prefs = KioskPrefs(RuntimeEnvironment.getApplication())
    private var ip: String? = "192.0.2.10"

    private fun item() = rows().filterIsInstance<SettingsItem.Action>().single { it.title == CoreSettings.SETUP_OVER_NETWORK }

    /** While setup is open by itself there is nothing to allow: the row only says where. */
    private fun info() = rows().filterIsInstance<SettingsItem.Info>().single { it.title() == CoreSettings.SETUP_OVER_NETWORK }

    private fun rows(): List<SettingsItem> {
        val core = CoreSettings(
            prefs, "1.0.0", status = { "" }, deviceSettings = null,
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {},
            panelIp = { ip }, hardware = MenuFixture.S1_HARDWARE,
        )
        return core.sections().getValue(SettingsPlace.SECURITY).items
    }

    @Test fun beforeHomeAssistantHasThePanelItSaysWhereToOpenThePage() {
        prefs.haSeen = false
        val d = info().detail()
        assertTrue(d, d.contains("http://192.0.2.10:8099/setup"))
        assertTrue(d, d.contains("until Home Assistant adds the panel"))
    }

    @Test fun afterwardsAllowOpensPairingForThirtyMinutes() {
        prefs.haSeen = true
        assertFalse("pairing is off once HA has the panel", prefs.lanPairingOpen)
        val action = item()
        assertEquals("Lets a computer on this network set the panel up, for 30 minutes.", action.detail())
        var answer: String? = "not called"
        action.run { answer = it }
        assertEquals(null, answer)
        assertTrue("Allow opened it", prefs.lanPairingOpen)
        val until = prefs.lanSetupUntil - System.currentTimeMillis()
        assertTrue("about 30 minutes: $until", until in 29 * 60_000L..30 * 60_000L)
        val d = item().detail()
        assertTrue(d, d.startsWith("On until ") && d.contains("http://192.0.2.10:8099/setup"))
    }

    @Test fun withoutWifiItLeavesTheAddressOut() {
        prefs.haSeen = false
        ip = null
        val d = info().detail()
        assertFalse(d, d.contains("http://"))
        assertTrue(d, d.contains("the panel's setup page"))
    }

    /** The window ends: pairing closes again (the deadline, not only "was it ever allowed"). */
    @Test fun pairingClosesWhenTheThirtyMinutesEnd() {
        prefs.haSeen = true
        prefs.armLanSetup()
        assertTrue(prefs.lanPairingOpen)
        val sp = dev.glassworks.SecretFiles.open(RuntimeEnvironment.getApplication(), "kiosk", dev.glassworks.secrets.SecretStore.keystore())
        sp.edit().putLong("lan_setup_until", System.currentTimeMillis() - 1).commit()
        assertFalse("the 30 minutes are over", prefs.lanPairingOpen)
        sp.edit().putLong("lan_setup_until", System.currentTimeMillis() + 60_000).commit()
        assertTrue("and a new window opens it", prefs.lanPairingOpen)
    }

    /** The Manage page draws the same row: HA admins open it without a panel code; offline code sessions still need the panel code (#33). */
    @Test fun theManagePageAllowsItOnlyForASignedInBrowser() {
        prefs.haSeen = true
        val section = CoreSettings(
            prefs, "1.0.0", status = { "" }, deviceSettings = null,
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {}, panelIp = { ip }, hardware = MenuFixture.S1_HARDWARE,
        ).sections().getValue(SettingsPlace.SECURITY)
        val key = dev.glassworks.pane.SettingsChange.changeable(section).first { (_, i) -> i is SettingsItem.Action && i.title == CoreSettings.SETUP_OVER_NETWORK }.first
        val f = dev.glassworks.manage.ManageFixture()
        f.statusFn = { f.status.copy(sections = listOf(section)) }
        val form = mapOf("section" to section.id, "key" to key, "value" to SettingsItem.Action.RUN)

        val stranger = f.Browser()
        val refused = stranger.post("/settings", form + ("csrf" to "x"))
        assertTrue("not signed in: back to sign-in (${refused.status})", refused.status == 303 && refused.headers["Location"] == "/")
        assertFalse("nothing opened", prefs.lanPairingOpen)

        val b = f.Browser().also { it.signInWithHa() }
        assertEquals("HA admin opens pairing without a panel code", 303, b.post("/settings", form + ("csrf" to b.csrf())).status)
        assertTrue("Allow opened pairing", prefs.lanPairingOpen)
        assertTrue("no panel code shown for HA admin", f.shown.isEmpty())

        // Offline code sessions still require the code on the panel.
        prefs.closeLanSetup()
        assertFalse(prefs.lanPairingOpen)
        val offline = f.Browser(remote = "192.0.2.78").also { c ->
            c.get("/")
            c.post("/manage/code", mapOf("next" to "/"))
            c.post("/manage/code", mapOf("next" to "/", "code" to f.shown.last()!!.code))
            f.now += 31_000
        }
        val asked = offline.post("/settings", form + ("csrf" to offline.csrf()))
        assertEquals("offline code session still asks for the panel's code", 200, asked.status)
        assertFalse("nothing opened without the code", prefs.lanPairingOpen)
        val code = f.shown.last()!!.code
        assertEquals(303, offline.post("/settings", form + mapOf("csrf" to offline.csrf(), "answer" to asked.answer()!!, "code" to code)).status)
        assertTrue("with the code, Allow opened pairing", prefs.lanPairingOpen)
    }
}
