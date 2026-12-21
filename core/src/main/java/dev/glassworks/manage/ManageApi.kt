/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.settings.copyKeys
import dev.glassworks.pane.copyKey
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection

/**
 * What the Manage pages share about a panel's settings: an item by its key (the same on every panel), the question a
 * change asks first, and how a change is named in the log.
 */
class ManageApi private constructor() {
    companion object {
        const val HELLO = "/manage/api/hello"

        /** Bumped when a page on an older panel couldn't read the answer any more. */
        const val VERSION = 1

        val REFUSED: String get() = manageText("manage.api.refused")
        val NO_HA: String get() = manageText("manage.api.address")
        val PER_PANEL: String get() = manageText("manage.api.perPanel")
        val ADDRESS_CHANGED: String get() = manageText("manage.api.changed")
        val BUSY: String get() = manageText("manage.api.busy")

        internal class CopyItem(val key: String, val path: String, val item: SettingsItem)

        /**
         * [section]'s changeable items with their copy keys: each step's own key ([dev.glassworks.pane.copyKey]) where it
         * has one, else the core's English title for its own sections ([copyKeys]), else the title as it reads now.
         */
        internal fun copyItems(section: SettingsSection): List<CopyItem> =
            SettingsChange.keyed(section, keyFallback(section.id)).map { CopyItem(it.key, it.path, it.item) }

        /**
         * A key step for a title in section [sectionId], for a step with no copy key: the core's English title for its
         * own sections ([copyKeys], their names before catalogs), else the title as it reads now.
         */
        internal fun keyFallback(sectionId: String): (String) -> String {
            val keys = copyKeys(sectionId)
            return { title -> keys[title] ?: title }
        }

        /** The item at copy key [key] in [section], as the Manage page and the API name it; null when it has none now. */
        internal fun find(section: SettingsSection, key: String): SettingsItem? = SettingsChange.find(section, key, keyFallback(section.id))

        /** The question the panel asks before setting [item] to [raw], or null when it asks none. */
        fun question(item: SettingsItem, raw: String): SettingsItem.Confirm? = when {
            item is SettingsItem.Switch && (raw == "on" || raw == "off") -> runCatching { item.confirm(raw == "on") }.getOrNull()
            item is SettingsItem.Action && raw == SettingsItem.Action.RUN -> item.confirm
            // A choice that asks first (the radio's role).
            item is SettingsItem.Choice -> runCatching { item.confirm(raw) }.getOrNull()
            else -> null
        }

        /** "Screen › Turn off when idle", for the Log. */
        fun what(section: SettingsSection, key: String) =
            "${section.title} › " + if (key == SettingsChange.MASTER) "on/off" else key.replace("/", " › ")

    }
}
