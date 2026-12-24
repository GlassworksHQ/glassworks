/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio

import android.app.Application
import dev.glassworks.i18n.Language
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.radio.ui.RadioFollowUp
import dev.glassworks.radio.ui.RadioTwin
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RadioLanguageTest {
    private val app = RuntimeEnvironment.getApplication()
    private val file = app.getSharedPreferences("zigbee-thread-language", 0)

    @After fun resetLanguage() = Language.reset()

    @Test fun panelLocalizesKnownDetailsWithoutChangingTheControllerStatus() {
        Language.setProfile("en")
        assertEquals("Unknown radio mode 'invalid'.", radioText("radio.unknownMode", "id" to "invalid"))
        val thread = ThreadRouterState(true, "router", "Home")
        val facts = RadioFollowUp.Facts(
            RadioMode.THREAD_ROUTER, "ok Thread router (repeater): ${thread.describe()}",
            HelperFacts(true, 3), ZigbeeStack.AQARA, true, thread, null, null,
        )
        assertEquals("Thread router (repeater) · joined “Home” as a router", RadioFollowUp.paneLine(facts))
        Language.setProfile("de")
        assertEquals("Thread-Router (Repeater) · als Router mit dem Netzwerk “Home” verbunden", RadioFollowUp.paneLine(facts))
        assertEquals("joined “Home” as a router", thread.describe())
        val zigbee = facts.copy(
            mode = RadioMode.ZIGBEE_ROUTER, status = "ok Zigbee router (repeater): in a network on channel 15", thread = null,
            panelDetail = { radioText("radio.onChannel", "channel" to 15) },
        )
        assertEquals(RadioFollowUp.Health.JOINED, RadioFollowUp.health(zigbee))
        assertEquals("mit einem Netzwerk auf Kanal 15 verbunden", RadioFollowUp.statusDetail(zigbee))
        assertEquals("Zigbee-Router (Repeater) · mit einem Netzwerk auf Kanal 15 verbunden", RadioFollowUp.paneLine(zigbee))
    }

    @Test fun copyFromEnglishToGerman() {
        Language.setProfile("en")
        var mode = RadioMode.THREAD
        val readout = object : RadioReadout {
            override fun controller(): RadioController? = null
            override fun running() = true
            override fun mode() = mode
            override fun haBase(): String? = null
            override fun panelIp(): String? = null
            override fun facts() = RadioFollowUp.Facts(
                mode, "ok ${mode.label}", HelperFacts(true, 3), ZigbeeStack.AQARA, false, null, null, null,
            )
        }
        val def = RadioDefinition(RadioPrefs(file), { false }, readout, RunningRadio())
        fun section() = SettingsSection("radio", RadioTwin.ROLE, RadioTwin.items(def) { request, done ->
            mode = (request as RadioFollowUp.Request.Mode).mode
            done(null)
        })

        val english = SettingsChange.keyed(section())
        val source = english.single { it.key == "Role" }
        val choice = source.item as SettingsItem.Choice
        val options = choice.options().map { it.first }
        val value = choice.value()
        assertEquals(RadioMode.THREAD.id, value)
        mode = RadioMode.ZIGBEE_TCP

        Language.setProfile("de")
        val german = section()
        val rows = SettingsChange.keyed(german)
        assertEquals(english.map { it.key }, rows.map { it.key })
        assertNotEquals(source.path, rows.single { it.key == source.key }.path)
        val target = requireNotNull(SettingsChange.find(german, source.key))
        assertEquals(options, (target as SettingsItem.Choice).options().map { it.first })
        var result: String? = "not applied"
        SettingsChange.change(target, value) { result = it }
        assertNull(result)
        assertEquals(RadioMode.THREAD, mode)
        assertEquals("Thread border router", mode.label)
        assertEquals("Rolle", RadioTwin.ROLE)
    }
}
