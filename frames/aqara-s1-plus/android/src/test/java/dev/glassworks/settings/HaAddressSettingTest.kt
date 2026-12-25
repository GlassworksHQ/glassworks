package dev.glassworks.settings

import android.app.Application
import dev.glassworks.KioskPrefs
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The Dashboard → Home Assistant address setting normalizes bare hosts/IPs to `http://<host>:8123`,
 * preserves explicit schemes/ports, maps blank or `auto` to [KioskPrefs.AUTO], and rejects invalid
 * values with an inline error instead of saving them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class HaAddressSettingTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs get() = KioskPrefs(app)

    private fun addressItem(pin: PinLock? = null, local: (String) -> Boolean = { true }, answers: (String) -> Boolean = { true }): SettingsItem.Text {
        val core = CoreSettings(
            prefs = prefs,
            version = "1.0.0",
            status = { "" },
            deviceSettings = null,
            licences = SettingsItem.Link(CoreSettings.LICENCES_TITLE, "") {},
            hardware = MenuFixture.S1_HARDWARE,
            pin = pin,
            homeProblem = { PinLock.homeProblem(it, local, answers) },
        )
        return core.sections().getValue(SettingsPlace.DASHBOARD).items
            .filterIsInstance<SettingsItem.Text>()
            .single { it.title == "Home Assistant" }
    }

    private fun save(item: SettingsItem.Text, input: String): String? {
        var result: String? = "unset"
        SettingsChange.change(item, input) { result = it }
        return result
    }

    /** Home Assistant's administrators are the way back from a forgotten PIN, so its address stays one they can sign in through. */
    @Test
    fun withAPinTheAddressStaysOnTheNetworkAndTheOneSavedHereCounts() {
        prefs.urlSetting = "http://homeassistant.local:8123"
        val pin = PinLock(app.getSharedPreferences("kiosk", android.content.Context.MODE_PRIVATE), home = { prefs.haBase })
        assertNull(pin.set("2580"))
        val item = addressItem(pin, local = { "example.com" !in it })
        fun saved(input: String): String? {
            val answer = java.util.concurrent.LinkedBlockingQueue<java.util.Optional<String>>()
            SettingsChange.change(item, input) { answer += java.util.Optional.ofNullable(it) }
            return answer.poll(10, java.util.concurrent.TimeUnit.SECONDS)!!.orElse(null)
        }
        assertTrue(saved("https://ha.example.com")!!.startsWith("With a settings PIN"))
        assertEquals("http://homeassistant.local:8123", prefs.urlSetting)
        assertNull(saved("192.0.2.20/lovelace/0"))
        assertEquals("http://192.0.2.20:8123/lovelace/0", prefs.urlSetting)
        assertTrue("changed past the PIN", pin.trustsHome())
        prefs.urlSetting = "http://192.0.2.66:8123"
        assertFalse("changed any other way", pin.trustsHome())
        assertNull(saved("192.0.2.20"))
        // Back to finding it automatically: only to one that was found, on the network.
        assertTrue("none found yet", saved("")!!.startsWith("With a settings PIN"))
        prefs.setHaUrl("https://ha.example.com", "mdns")
        assertTrue("one that's away", saved("auto")!!.startsWith("With a settings PIN"))
        assertEquals("http://192.0.2.20:8123", prefs.urlSetting)
        prefs.setHaUrl("http://192.0.2.10:8123", "mdns")
        assertNull(saved(""))
        assertTrue(prefs.urlSetting.equals(KioskPrefs.AUTO, ignoreCase = true) && pin.trustsHome())
        assertNull(pin.clear())
        assertNull(saved("https://ha.example.com"))
    }

    /**
     * The router gave Home Assistant a new address, and the panel still has the old one as found: a PIN that went with it
     * would shut the administrators out for good once the panel finds the new one.
     */
    @Test
    fun aPinNeverGoesWithAnAddressNothingAnswersAt() {
        prefs.urlSetting = "http://192.0.2.20:8123"
        prefs.setHaUrl("http://192.0.2.10:8123", "mdns")
        val pin = PinLock(app.getSharedPreferences("kiosk", android.content.Context.MODE_PRIVATE), home = { prefs.haBase })
        assertNull(pin.set("2580"))
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        val item = addressItem(pin) { asked += it; it == "http://192.0.2.30:8123" }
        fun saved(input: String): String? {
            val answer = java.util.concurrent.LinkedBlockingQueue<java.util.Optional<String>>()
            SettingsChange.change(item, input) { answer += java.util.Optional.ofNullable(it) }
            return answer.poll(10, java.util.concurrent.TimeUnit.SECONDS)!!.orElse(null)
        }
        assertTrue(saved("auto")!!.contains("has to answer"))
        assertEquals("the one it would use is asked", listOf("http://192.0.2.10:8123"), asked)
        assertEquals("nothing changed", "http://192.0.2.20:8123", prefs.urlSetting)
        assertTrue(pin.trustsHome())
        prefs.setHaUrl("http://192.0.2.30:8123", "mdns")
        assertNull(saved("auto"))
        assertTrue(pin.trustsHome())
        prefs.setHaUrl("http://192.0.2.66:8123", "mdns")
        assertFalse("another one found later", pin.trustsHome())
    }

    @Test
    fun normalizesBareHostsAndPreservesExplicitSchemesAndPorts() {
        val item = addressItem()

        assertNull(save(item, "192.0.2.10"))
        assertEquals("http://192.0.2.10:8123", prefs.urlSetting)

        assertNull(save(item, "192.0.2.10:80"))
        assertEquals("http://192.0.2.10:80", prefs.urlSetting)

        assertNull(save(item, "homeassistant.local/lovelace/0"))
        assertEquals("http://homeassistant.local:8123/lovelace/0", prefs.urlSetting)

        assertNull(save(item, "[fd00::5]"))
        assertEquals("http://[fd00::5]:8123", prefs.urlSetting)

        assertNull(save(item, "https://ha.example.com"))
        assertEquals("https://ha.example.com", prefs.urlSetting)

        assertNull(save(item, "http://ha.example.com"))
        assertEquals("http://ha.example.com", prefs.urlSetting)
    }

    @Test
    fun blankAndAutoSaveAutoAndDisplayFoundAutomatically() {
        val item = addressItem()
        prefs.setHaUrl("http://192.0.2.10:8123", "mdns")

        assertNull(save(item, "192.0.2.20"))
        assertEquals("http://192.0.2.20:8123", prefs.urlSetting)

        assertNull(save(item, ""))
        assertEquals(KioskPrefs.AUTO, prefs.urlSetting)
        assertEquals("", item.value())
        assertEquals("192.0.2.10 · found automatically", SettingsChange.shown(item))

        assertNull(save(item, "192.0.2.20"))
        assertNull(save(item, "AUTO"))
        assertEquals(KioskPrefs.AUTO, prefs.urlSetting)

        assertTrue(item.hint.contains("homeassistant.local:8123"))
    }

    @Test
    fun invalidAddressReturnsInlineErrorWithoutOverwritingSavedValue() {
        val item = addressItem()
        prefs.urlSetting = "http://192.0.2.10:8123"

        for (bad in listOf("not a url", "ftp://192.0.2.10", "192.0.2.10:99999", "javascript:alert(1)", "http://")) {
            val err = save(item, bad)
            assertEquals("expected error for <$bad>", CoreSettings.HA_ADDRESS_ERROR, err)
            assertEquals("saved value untouched after <$bad>", "http://192.0.2.10:8123", prefs.urlSetting)
        }
    }
}
