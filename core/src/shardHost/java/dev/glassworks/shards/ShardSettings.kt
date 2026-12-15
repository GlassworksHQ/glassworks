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
    is Setting.SignIn -> key
    is Setting.Password -> key
    is Setting.Button -> key
    else -> null
}

/** Both surfaces save the same typed values that the shard and its CONFIG entities read. */
internal fun shardSection(
    id: String, name: String, settings: List<Setting>, prefs: SharedPreferences, secrets: ShardSecrets,
    current: (String) -> Setting?,
    pressed: (String) -> Unit = {},
    changed: (String) -> Unit,
): SettingsSection {
    // An editor can outlive its list. Labels may change, but the value must still fit the current control.
    fun save(original: Setting, value: Any, done: (String?) -> Unit) {
        val key = requireNotNull(original.settingKey())
        val now = current(key)
        if (now == null || original.javaClass != now.javaClass) return done(SettingsChange.CANT_NOW)
        val edit = prefs.edit()
        when (now) {
            is Setting.Switch -> edit.putBoolean(key, value as Boolean)
            is Setting.Text -> edit.putString(key, value as String)
            is Setting.Choice -> {
                if (now.options.none { it.value == value }) return done(SettingsChange.PICK)
                edit.putString(key, value as String)
            }
            is Setting.Number -> {
                val number = value as Float
                if (number !in now.min..now.max || SettingsChange.snap(number, now.min, now.max, now.step) != number) {
                    return done(SettingsChange.CANT_NOW)
                }
                edit.putFloat(key, number)
            }
            else -> return done(SettingsChange.CANT_NOW)
        }
        edit.apply()
        changed(key)
        done(null)
    }

    val items = buildList<SettingsItem> {
        for (s in settings) {
            val item = when (s) {
                is Setting.Note -> SettingsItem.Note { s.text }
                // A command, not a value: nothing saved. Manage runs it only for a Home Assistant sign-in (an
                // administrator), since a button may act on the panel (a call opens its microphone).
                is Setting.Button -> SettingsItem.Action(s.title, { s.detail }, s.label, needsHomeAssistant = true) { done ->
                    if (current(s.key) !is Setting.Button) return@Action done(SettingsChange.CANT_NOW)
                    pressed(s.key)
                    done(null)
                }
                is Setting.Switch -> SettingsItem.Switch(s.title, s.detail, { prefs.getBoolean(s.key, s.default) }) { v, done -> save(s, v, done) }
                is Setting.Text -> SettingsItem.Text(s.title, s.detail, SettingsItem.TextKind.PLAIN, { prefs.getString(s.key, s.default) ?: s.default }) { v, done -> save(s, v, done) }
                is Setting.Choice -> SettingsItem.Choice(
                    s.title, { prefs.getString(s.key, s.default) ?: s.default }, { s.options.map { it.value to it.label } },
                ) { v, done -> save(s, v, done) }
                // The password goes to the secrets, never the prefs, and no surface reads it back: the row only knows
                // whether one is set. SettingsChange.signIn checks what's typed before this runs.
                is Setting.SignIn -> SettingsItem.SignIn(s.title, isSet = { secrets.has(s.key) }, user = { prefs.getString(s.key, null) }) { v, done ->
                    val now = current(s.key)
                    if (now !is Setting.SignIn) return@SignIn done(SettingsChange.CANT_NOW)
                    if (v == null) {
                        // The password goes first: a clear that couldn't remove it says so, and leaves the user name too.
                        if (!secrets.removed(s.key)) return@SignIn done(SettingsChange.CANT_NOW)
                        prefs.edit().remove(s.key).apply()
                    } else {
                        // The password first, too: when it can't be sealed now, nothing changes, the user name included.
                        val (user, password) = v
                        if (password != null && !secrets.put(s.key, password)) return@SignIn done(SettingsChange.CANT_NOW)
                        prefs.edit().putString(s.key, user).apply()
                    }
                    changed(s.key)
                    done(null)
                }
                // A secret alone: written to the secrets, never read back. No user name, no prefs.
                is Setting.Password -> SettingsItem.SignIn(s.title, isSet = { secrets.has(s.key) }, askUser = false) { v, done ->
                    if (current(s.key) !is Setting.Password) return@SignIn done(SettingsChange.CANT_NOW)
                    if (v == null) {
                        if (!secrets.removed(s.key)) return@SignIn done(SettingsChange.CANT_NOW)
                    } else {
                        val password = v.second
                        if (password != null && !secrets.put(s.key, password)) return@SignIn done(SettingsChange.CANT_NOW)
                    }
                    changed(s.key)
                    done(null)
                }
                is Setting.Number -> SettingsItem.Slider(
                    s.title, { prefs.getFloat(s.key, s.default) }, s.min, s.max, s.step,
                    { (SettingsChange.plain(it) + " " + s.unit).trimEnd() },
                ) { v, done -> save(s, v, done) }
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
