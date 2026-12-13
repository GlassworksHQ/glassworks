/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import dev.glassworks.shard.Setting

internal fun Setting.settingKey(): String? = when (this) {
    is Setting.Switch -> key
    is Setting.Text -> key
    is Setting.Choice -> key
    is Setting.Number -> key
    else -> null
}

/** Both surfaces save the same typed values that the shard and its CONFIG entities read. */
internal fun shardSection(
    id: String, name: String, settings: List<Setting>, prefs: SharedPreferences,
    save: (Setting, SharedPreferences.Editor) -> Unit,
): SettingsSection {
    val items = buildList<SettingsItem> {
        for (s in settings) {
            val item = when (s) {
                is Setting.Note -> SettingsItem.Note { s.text }
                is Setting.Switch -> SettingsItem.Switch(s.title, s.detail, { prefs.getBoolean(s.key, s.default) }) { v, done ->
                    save(s, prefs.edit().putBoolean(s.key, v))
                    done(null)
                }
                is Setting.Text -> SettingsItem.Text(s.title, s.detail, SettingsItem.TextKind.PLAIN, { prefs.getString(s.key, s.default) ?: s.default }) { v, done ->
                    save(s, prefs.edit().putString(s.key, v))
                    done(null)
                }
                is Setting.Choice -> SettingsItem.Choice(
                    s.title, { prefs.getString(s.key, s.default) ?: s.default }, { s.options.map { it.value to it.label } },
                ) { v, done ->
                    save(s, prefs.edit().putString(s.key, v))
                    done(null)
                }
                is Setting.Number -> SettingsItem.Slider(
                    s.title, { prefs.getFloat(s.key, s.default) }, s.min, s.max, s.step,
                    { (SettingsChange.plain(it) + " " + s.unit).trimEnd() },
                ) { v, done ->
                    save(s, prefs.edit().putFloat(s.key, v))
                    done(null)
                }
                else -> continue
            }
            // The SDK allows "on"; only the host's master switch may use that copy key.
            val key = s.settingKey()
            if (key != null) item.keyed(if (key == SettingsChange.MASTER) "setting:on" else key)
            add(item)
            val note = when (s) {
                is Setting.Choice -> s.detail
                is Setting.Number -> s.detail
                else -> ""
            }
            if (note.isNotEmpty()) add(SettingsItem.Note { note })
        }
    }
    return SettingsSection(id, name, items, source = settings)
}
