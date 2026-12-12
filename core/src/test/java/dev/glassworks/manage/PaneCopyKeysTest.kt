/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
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
    fun aTitlePathNeverStandsForAnotherItemsKey() {
        // "Wecken" is the first switch's title and, by chance, the second one's key: each space finds its own item.
        val first = SettingsItem.Switch("Wecken", "", { true }) { _, done -> done(null) }.keyed("wake")
        val second = SettingsItem.Switch("Lautstärke", "", { true }) { _, done -> done(null) }.keyed("Wecken")
        val s = SettingsSection("lamp", "Lamp", listOf(first, second))
        assertSame(second, SettingsChange.find(s, "Wecken"))
        assertSame(first, SettingsChange.findByPath(s, "Wecken"))
        assertSame(first, ManageApi.find(s, "wake"))
        assertNull(SettingsChange.find(s, "Lautstärke"))
    }

    @Test
    fun aSectionsOnOffIsNoItemsKey() {
        val master = SettingsItem.Switch("Lamp", "", { true }) { _, done -> done(null) }
        val power = SettingsItem.Switch("Strom", "", { true }) { _, done -> done(null) }.keyed("power")
        val s = SettingsSection("lamp", "Lamp", listOf(power), master = master)
        assertEquals(listOf(SettingsChange.MASTER, "power"), ManageApi.copyItems(s).map { it.key })
        assertSame(master, ManageApi.find(s, SettingsChange.MASTER))
        assertSame(power, ManageApi.find(s, "power"))
        val refused = runCatching { SettingsItem.Switch("Ein", "", { true }) { _, done -> done(null) }.keyed(SettingsChange.MASTER) }
        assertTrue(refused.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun aFormMadeInGermanLandsAfterTheLanguageChangesToEnglish() {
        // The Manage page renders the German page; the person posts after the panel went English.
        val pages = ManagePages()
        val viewer = ManagePages.Viewer("Alex", "")
        val status = PanelStatus("Glassworks Panel", "Android", "1.2", 0L, null, emptyList(), emptyList(), emptyList(), emptyList())
        val html = pages.section(status, viewer, "/lamp", "Lampe", null, lamp("Verhalten", "Aufwachen"))
        val posted = Regex("""name="key" value="([^"]+)"""").findAll(html).map { it.groupValues[1] }.toList()
        assertTrue(html, "behaviour/wake" in posted)
        val english = lamp("Behaviour", "Wake")
        val item = ManageApi.find(english, "behaviour/wake")
        assertSame(ManageApi.copyItems(english)[0].item, item)
        (item as SettingsItem.Switch).save(false) { }
        assertEquals("Wake=false", saved)
    }
}
