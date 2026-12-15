/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import dev.glassworks.settings.settingsText
import dev.glassworks.shard.Setting
import org.json.JSONArray

internal fun Setting.settingKey(): String? = when (this) {
    is Setting.Switch -> key
    is Setting.Text -> key
    is Setting.Choice -> key
    is Setting.Number -> key
    is Setting.SignIn -> key
    is Setting.Password -> key
    is Setting.Button -> key
    is Setting.EntityPicker -> key
    is Setting.TextList -> key
    is Setting.Color -> key
    is Setting.TimeOfDay -> key
    else -> null
}

/** Every setting, a [Setting.ShownWhen]'s own in its place: what holds values, whether it shows now or not. */
internal fun List<Setting>.flat(): List<Setting> = flatMap { if (it is Setting.ShownWhen) it.settings else listOf(it) }

/**
 * What a [Setting.Button]'s row says while its work runs and after ([dev.glassworks.shard.SettingsHost.progress],
 * `finished`): [fraction] while it works (null: no telling), else [result], [ok] false for a problem.
 */
class ShardButtonLine(val fraction: Float?, val result: String?, val ok: Boolean) {
    /** The row's line, in the panel's words around the shard's. */
    fun text(): String = when {
        result != null && ok -> result
        result != null -> settingsText("settings.shardSetting.failed", "result" to result)
        fraction != null -> settingsText("settings.shardSetting.workingPercent", "percent" to (fraction.coerceIn(0f, 1f) * 100).toInt())
        else -> settingsText("settings.shardSetting.working")
    }
}

/**
 * Whether [now], the setting under a key at write time, is still the one an editor was made for, [original]: the same
 * kind, and for an entity picker the same single or multiple, so a shard's update that changed it never gets a value
 * saved in the other's format.
 */
internal fun sameKind(original: Setting, now: Setting?): Boolean =
    now != null && original.javaClass == now.javaClass &&
        (original !is Setting.EntityPicker || original.multiple == (now as Setting.EntityPicker).multiple)

/** What an entity picker says while there's no list: reading it, or that it can't be read now. */
private fun entitiesNote(entities: ShardEntityList) = SettingsItem.Note {
    if (entities.reading) settingsText("settings.shardSetting.entitiesLoading") else settingsText("settings.shardSetting.entitiesUnavailable")
}

/** A time of day as the pickers show it, `07:30`. */
internal fun timeOfDay(minutes: Int): String = "%02d:%02d".format(java.util.Locale.ROOT, minutes / 60, minutes % 60)

/** The value of [setting] in [prefs] as a [Setting.ShownWhen] compares it: a String, whatever its kind. */
private fun shownValue(setting: Setting?, prefs: SharedPreferences): String? = runCatching {
    when (setting) {
        is Setting.Switch -> prefs.getBoolean(setting.key, setting.default).toString()
        is Setting.Text -> prefs.getString(setting.key, setting.default)
        is Setting.Choice -> prefs.getString(setting.key, setting.default)
        is Setting.Number -> SettingsChange.plain(prefs.getFloat(setting.key, setting.default))
        is Setting.TimeOfDay -> prefs.getInt(setting.key, setting.default).toString()
        is Setting.Color -> "#%06x".format(prefs.getInt(setting.key, setting.default))
        is Setting.EntityPicker -> if (setting.multiple) null else prefs.getString(setting.key, null)
        else -> null
    }
}.getOrNull()

/** A [Setting.TextList]'s or a multiple [Setting.EntityPicker]'s list now. */
private fun listValue(setting: Setting, prefs: SharedPreferences): List<String> =
    if (setting is Setting.TextList && !prefs.contains(setting.key)) setting.default else Setting.list(prefs, setting.settingKey() ?: return emptyList())

/** Both surfaces save the same typed values that the shard and its CONFIG entities read. */
internal fun shardSection(
    id: String, name: String, settings: List<Setting>, prefs: SharedPreferences, secrets: ShardSecrets,
    current: (String) -> Setting?,
    pressed: (String) -> Unit = {},
    entities: ShardEntityList = ShardEntityList.NONE,
    buttonLine: (String) -> ShardButtonLine? = { null },
    changed: (String) -> Unit,
): SettingsSection {
    // An editor can outlive its list. Labels may change, but the value must still fit the current control.
    fun save(original: Setting, value: Any, done: (String?) -> Unit) {
        val key = requireNotNull(original.settingKey())
        val now = current(key)
        if (!sameKind(original, now)) return done(SettingsChange.CANT_NOW)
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

    /** Runs [write] when [original] is still the setting under its key, as [save] checks. */
    fun still(original: Setting, done: (String?) -> Unit, write: (SharedPreferences.Editor) -> String?) {
        val key = requireNotNull(original.settingKey())
        if (!sameKind(original, current(key))) return done(SettingsChange.CANT_NOW)
        val edit = prefs.edit()
        write(edit)?.let { return done(it) }
        edit.apply()
        changed(key)
        done(null)
    }

    // A list's read, change and write happen under one lock, the prefs' own: both surfaces save on the main thread
    // today, but an edit from one can never be lost to the other's, whatever thread it comes from.
    fun saveList(original: Setting, done: (String?) -> Unit, change: (List<String>) -> Pair<List<String>?, String?>) {
        val key = requireNotNull(original.settingKey())
        val why = synchronized(prefs) {
            val now = current(key)
            if (!sameKind(original, now)) return@synchronized SettingsChange.CANT_NOW
            val (next, refused) = change(listValue(now!!, prefs))
            if (next == null) return@synchronized refused
            prefs.edit().putString(key, JSONArray(next).toString()).commit()
            null
        }
        if (why != null) return done(why)
        changed(key)
        done(null)
    }

    /** A list's rows, each with Remove, then its way to add one: a [Setting.TextList]'s or a multiple picker's. */
    fun listGroup(s: Setting, title: String, detail: String, label: (String) -> Pair<String, String>, adder: SettingsItem?): SettingsItem {
        val rows = buildList<SettingsItem> {
            if (detail.isNotEmpty()) add(SettingsItem.Note { detail })
            val values = listValue(s, prefs)
            if (values.isEmpty()) add(SettingsItem.Note { settingsText("settings.shardSetting.empty") })
            values.forEachIndexed { n, v ->
                val (rowTitle, rowDetail) = label(v)
                add(SettingsItem.Action(rowTitle, { rowDetail }, settingsText("settings.shardSetting.remove")) { done ->
                    saveList(s, done) { now -> now.filter { it != v } to null }
                }.keyed("item-$n"))
            }
            if (adder != null) add(adder.keyed("add"))
        }
        return SettingsItem.Group(title, rows)
    }

    val shown = settings.flatMap { s ->
        if (s !is Setting.ShownWhen) listOf(s)
        else if (shownValue(settings.flat().firstOrNull { it.settingKey() == s.key }, prefs) in s.values) s.settings
        else emptyList()
    }
    val items = buildList<SettingsItem> {
        for (s in shown) {
            val item = when (s) {
                is Setting.Note -> SettingsItem.Note { s.text }
                // A command, not a value: nothing saved. Manage runs it only for a Home Assistant sign-in (an
                // administrator), since a button may act on the panel (a call opens its microphone).
                is Setting.Button -> SettingsItem.Action(s.title, { buttonLine(s.key)?.text() ?: s.detail }, s.label, needsHomeAssistant = true) { done ->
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
                // Saved as an Int, 0xRRGGBB; both surfaces edit it as #rrggbb (SettingsChange checks what's typed).
                is Setting.Color -> SettingsItem.Text(
                    s.title, "", SettingsItem.TextKind.COLOR,
                    { "#%06x".format(runCatching { prefs.getInt(s.key, s.default) }.getOrDefault(s.default)) },
                ) { v, done ->
                    val rgb = v.removePrefix("#").takeIf { it.length == 6 }?.toIntOrNull(16) ?: return@Text done(SettingsChange.CANT_NOW)
                    still(s, done) { it.putInt(s.key, rgb); null }
                }
                // Picked in 15-minute steps, never typed; a value between steps (a default, an old one) stays offered.
                is Setting.TimeOfDay -> SettingsItem.Choice(
                    s.title, { runCatching { prefs.getInt(s.key, s.default) }.getOrDefault(s.default).toString() },
                    {
                        val now = runCatching { prefs.getInt(s.key, s.default) }.getOrDefault(s.default)
                        ((0 until 24 * 60 step 15).toList() + now + s.default).distinct().sorted().map { it.toString() to timeOfDay(it) }
                    },
                ) { v, done ->
                    val minutes = v.toIntOrNull()?.takeIf { it in 0 until 24 * 60 } ?: return@Choice done(SettingsChange.PICK)
                    still(s, done) { it.putInt(s.key, minutes); null }
                }
                is Setting.EntityPicker -> if (s.multiple) {
                    val names = entities.now()?.toMap().orEmpty()
                    val add = entities.inDomains(s.domains)?.let { all ->
                        SettingsItem.Choice(settingsText("settings.shardSetting.addEntity"), { "" }, {
                            val picked = listValue(s, prefs).toSet()
                            all.filter { it.first !in picked }
                        }, group = { it.substringBefore('.') }) { v, done ->
                            if (v.isEmpty()) return@Choice done(SettingsChange.PICK)
                            saveList(s, done) { now -> if (v in now) null to settingsText("settings.shardSetting.duplicate") else (now + v) to null }
                        }
                    } ?: entitiesNote(entities)
                    listGroup(s, s.title, s.detail, { v -> (names[v] ?: v) to v }, add)
                } else {
                    SettingsItem.Choice(
                        s.title, { runCatching { prefs.getString(s.key, null) }.getOrNull().orEmpty() },
                        {
                            val picked = runCatching { prefs.getString(s.key, null) }.getOrNull()
                            val all = entities.inDomains(s.domains).orEmpty()
                            listOf("" to settingsText("settings.shardSetting.noEntity")) +
                                (if (picked != null && all.none { it.first == picked }) listOf(picked to picked) else emptyList()) + all
                        },
                        group = { if (it.isEmpty()) "" else it.substringBefore('.') },
                    ) { v, done ->
                        still(s, done) { edit -> if (v.isEmpty()) edit.remove(s.key) else edit.putString(s.key, v); null }
                    }
                }
                is Setting.TextList -> {
                    val full = listValue(s, prefs).size >= s.maxItems
                    val add = if (full) SettingsItem.Note { settingsText("settings.shardSetting.full") }
                    else SettingsItem.Text(settingsText("settings.shardSetting.addText"), "", SettingsItem.TextKind.PLAIN, { "" }) { v, done ->
                        val text = v.trim()
                        if (text.isEmpty()) return@Text done(settingsText("settings.shardSetting.blank"))
                        saveList(s, done) { now ->
                            when {
                                text in now -> null to settingsText("settings.shardSetting.duplicate")
                                now.size >= s.maxItems -> null to settingsText("settings.shardSetting.full")
                                else -> (now + text) to null
                            }
                        }
                    }
                    listGroup(s, s.title, s.detail, { v -> v to "" }, add)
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
                is Setting.TimeOfDay -> s.detail
                is Setting.Color -> s.detail
                is Setting.EntityPicker -> if (s.multiple) "" else s.detail
                else -> ""
            }
            if (note.isNotEmpty()) add(SettingsItem.Note { note })
            // One entity, before Home Assistant's list is here: the choice offers only None, and this says why.
            if (s is Setting.EntityPicker && !s.multiple && entities.inDomains(s.domains) == null) add(entitiesNote(entities))
        }
    }
    return SettingsSection(id, name, items, source = settings)
}
