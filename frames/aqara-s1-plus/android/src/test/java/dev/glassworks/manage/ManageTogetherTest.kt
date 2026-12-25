/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.CoreSettings
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Manage's parts beside each other: what one keeps to itself, no other gives away. */
class ManageTogetherTest {
    private val joined = ArrayList<String>()
    private val pins = ArrayList<String?>()
    private val f = ManageFixture().also { f ->
        f.remoteAllowed = true
        f.statusFn = { f.status.copy(sections = f.status.sections + listOf(
            SettingsSection(CoreSettings.NETWORK, "Network", listOf(SettingsItem.Wifi("Wi-Fi", { "Brightside Home" }, "Pick one.", "Change",
                nearby = { listOf("Garden Shed") }) { name, _, d -> joined += name; d(null) })),
            SettingsSection(ManagePages.SECURITY, "Security", listOf(SettingsItem.SignIn("Settings PIN", { true }, askUser = false, digits = 4..8) { v, d -> pins += v?.second; d(null) })),
        )) }
    }
    private val api = mapOf("authorization" to "Bearer ACCESS", "origin" to "http://192.0.2.41:8099")
    private val b = f.Browser()

    private val secrets = listOf("Brightside", "Garden Shed")

    /**
     * The Network page's rows (its networks nearby among them) and the PIN: not in a file someone keeps or sends on, nor in
     * what another panel's page reads. That one's Wi-Fi tile does name the network the panel is on, as its Overview does.
     */
    @Test fun noBackupOrFleetCallCarriesTheNetworkPageOrThePin() {
        b.signInWithHa()
        for (p in listOf(ManageFleet.BACKUP, ManageFleet.HEALTH, ManageApi.SETTINGS)) {
            val r = b.get(p, api)
            assertEquals(p, 200, r.status)
            for (s in secrets) assertFalse("$p has $s", r.text().contains(s))
        }
        for (s in secrets) assertFalse(b.get(ManageBackup.DOWNLOAD).text().contains(s))
        val settings = JSONObject(b.get(ManageFleet.BACKUP, api).text()).getJSONArray("settings").let { a -> (0 until a.length()).map(a::getJSONObject) }
        assertTrue("the file has the panel's other settings", settings.isNotEmpty())
        assertEquals("not even that there is a PIN", emptyList<JSONObject>(), settings.filter { it.getString("section") == ManagePages.SECURITY })
    }

    /** An administrator's token from another panel's page changes settings, never the panel's own locks. */
    @Test fun theSettingsApiTurnsAwayBoth() {
        for ((section, key) in listOf(CoreSettings.NETWORK to "Wi-Fi", ManagePages.SECURITY to "Settings PIN", ManagePages.SECURITY to CoreSettings.REMOTE)) {
            val r = b.post(ManageApi.SETTINGS, mapOf("section" to section, "key" to key, "value" to "1234"), api)
            assertTrue("$key: ${r.status}", r.status == 404 || r.status == 422)
        }
        assertTrue(joined.isEmpty() && pins.isEmpty())
    }
}
