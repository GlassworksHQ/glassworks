/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed

/**
 * The way from a screensaver shard's own page to the Screen page. Which screensaver shows, when it starts and what
 * closes it are the panel's settings, the same for every screensaver, but people look for them with the shard's.
 */
internal object SaverRow {
    /** The id of shard [shard]'s section. */
    private fun sectionId(shard: String) = "shard_$shard"

    /**
     * [sections] with the row first on the page of each of [screensavers] (id to name). One without settings of its own
     * gets a page for it. [chosen] is the screensaver in use, or empty.
     */
    fun with(sections: List<SettingsSection>, screensavers: List<Pair<String, String>>, chosen: String): List<SettingsSection> {
        val rows = screensavers.associate { (id, _) -> sectionId(id) to item(id == chosen) }
        val own = sections.map { s ->
            val row = rows[s.id] ?: return@map s
            SettingsSection(s.id, s.title, listOf(row) + s.items, s.heading, s.master, s.status, s.unavailable, s.source, s.covers)
        }
        val without = screensavers.filter { (id, _) -> sections.none { it.id == sectionId(id) } }
        return own + without.map { (id, name) -> SettingsSection(sectionId(id), name, listOf(rows.getValue(sectionId(id)))) }
    }

    private fun item(chosen: Boolean): SettingsItem {
        val screen = "screen" to settingsText("settings.screen.title")
        return SettingsItem.Link(
            settingsText("settings.screen.saver"),
            if (chosen) settingsText("settings.shards.saver", screen) else settingsText("settings.shards.saverUnused", screen),
            section = CoreSettings.SCREEN,
        ).keyed("panel:screensaver") // no shard's own key has a colon
    }
}
