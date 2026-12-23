/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pane

import android.app.Application
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.SwitchEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The names of a panel's relays, the same for every pane that has any. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RelayNamesTest {
    private var told = 0
    private fun names(key: String? = null) = { RuntimeEnvironment.getApplication().getSharedPreferences("relay-names", 0) }
        .let { file -> if (key == null) RelayNames(file, { told++ }) else RelayNames(file, { told++ }, key) }
    private val names = names()

    private fun relays(n: Int) = (1..n).map { LocalRelay(it, { true }, {}, { names[it] }) }
    private fun fields(n: Int) = (names.setting(relays(n)) as SettingsItem.Group).items.map { it as SettingsItem.Text }

    @Test fun aNameIsOneShortLineAndBlankIsTheNumberAgain() {
        assertEquals(null, names[1])
        names[1] = "  Kitchen\n\tlights "
        assertEquals("Kitchen lights", names[1])
        assertEquals("kept for the next start", "Kitchen lights", names()[1])
        assertEquals("another relay's is its own", null, names[2])
        names[1] = "x".repeat(80)
        assertEquals(RelayNames.MAX, names[1]!!.length)
        names[1] = "x".repeat(31) + "\uD83D\uDCA1"
        assertEquals("no half an emoji", "x".repeat(31), names[1])
        names[1] = "x".repeat(30) + "\uD83D\uDCA1"
        assertEquals("one that fits stays", "x".repeat(30) + "\uD83D\uDCA1", names[1])
        names[1] = "  "
        assertEquals(null, names[1])
        assertEquals("Home Assistant hears each one", 5, told)
    }

    @Test fun panesThatShareAFileKeepTheirOwn() {
        names[1] = "Kitchen"
        assertEquals(null, names("other_")[1])
    }

    @Test fun homeAssistantSetsItNextToTheSwitchWhichKeepsItsName() {
        val switch = SwitchEntity("relay_1", "Relay 1", get = { true }, set = {})
        val e = names.entity(1, switch)
        assertEquals(listOf("relay_1_name", "Relay 1 name"), listOf(e.objectId, e.name))
        assertTrue(e.disabledByDefault && e.category == EntityCategory.CONFIG)
        assertTrue("not from anyone on a panel without a key", e.authOnly)
        e.command(ProtoMessage(ProtoWriter().fixed32(1, e.key, true).string(2, "Hall").toByteArray()))
        assertEquals("Hall", names[1])
        assertEquals("Hall", e.shownState())
        assertEquals("Relay 1", switch.name)
    }

    @Test fun theSettingsHaveAFieldForEachThatIsNeverCopiedToAnotherPanel() {
        assertEquals(listOf("Relay"), fields(1).map { it.title })
        assertEquals(listOf("Relay 1", "Relay 2"), fields(2).map { it.title })
        assertTrue(fields(2).all { it.perPanel })
        fields(2)[1].save("Hall") { assertEquals(null, it) }
        assertEquals(listOf("", "Hall"), fields(2).map { it.value() })
        assertEquals("under the relay's own toggle", listOf("", "Hall"), relays(2).map { it.setting("Relay", "").detail })
        assertEquals("what the pane has to say comes first", "Unknown", relays(2)[1].setting("Relay", "Unknown").detail)
    }
}
