/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * A pane's settings copied between panels by copy key (#1350): a German panel and an English one name a keyed setting
 * the same, whatever its titles read. A setting without a key goes by its titles, as before keys.
 */
class PaneCopyKeysTest {
    private var saved = ""

    /** The lamp pane's page, its titles in a panel's language: [group] holds [wake], keyed or not. */
    private fun lamp(group: String, wake: String, keyed: Boolean = true): SettingsSection {
        val wakeItem = SettingsItem.Switch(wake, "", { true }) { on, done -> saved = "$wake=$on"; done(null) }
        val volume = SettingsItem.Slider(if (keyed) "Lautstärke" else "Volume", { 0.5f }, 0f, 1f, 0.1f, { "" }) { _, done -> done(null) }
        val items = if (keyed) listOf(SettingsItem.Group(group, listOf(wakeItem.keyed("wake"), volume)).keyed("behaviour"))
            else listOf(SettingsItem.Group(group, listOf(wakeItem, volume)))
        return SettingsSection("lamp", "Lamp", items)
    }

    @Test
    fun aKeyedSettingKeepsItsNameAcrossLanguages() {
        val german = lamp("Verhalten", "Aufwachen")
        val english = lamp("Behaviour", "Wake")
        val de = ManageApi.copyItems(german)
        val en = ManageApi.copyItems(english)
        assertEquals("behaviour/wake", de[0].key)
        assertEquals(de[0].key, en[0].key)
        // The path still says it in the panel's words, for the page.
        assertEquals("Verhalten/Aufwachen", de[0].path)
        assertEquals("Behaviour/Wake", en[0].path)

        // The English page's key finds the German panel's setting, as a copy from one to the other sends it.
        val target = ManageApi.copyItems(german).first { it.key == en[0].key }.item
        assertSame(de[0].item, target)
        assertSame(de[0].item, SettingsChange.find(german, en[0].key))
        // A step without a key under a keyed group goes by its title.
        assertEquals("behaviour/Lautstärke", de[1].key)
    }

    @Test
    fun aSettingWithoutAKeyGoesByItsTitlesAsBefore() {
        val plain = lamp("Behaviour", "Wake", keyed = false)
        val rows = ManageApi.copyItems(plain)
        assertEquals(listOf("Behaviour/Wake", "Behaviour/Volume"), rows.map { it.key })
        assertEquals(rows.map { it.key }, rows.map { it.path })
        assertSame(rows[0].item, SettingsChange.find(plain, "Behaviour/Wake"))
        assertEquals(listOf("Behaviour/Wake", "Behaviour/Volume"), SettingsChange.changeable(plain).map { it.first })
    }

    @Test
    fun aPageMadeInOneLanguageFindsAKeyedSettingByItsOldTitlePathToo() {
        // A form made before a change of language posts the title path; the keyed item is still there.
        val german = lamp("Verhalten", "Aufwachen")
        assertSame(ManageApi.copyItems(german)[0].item, SettingsChange.find(german, "Verhalten/Aufwachen"))
        assertSame(ManageApi.copyItems(german)[0].item, SettingsChange.find(german, "behaviour/wake"))
    }
}
