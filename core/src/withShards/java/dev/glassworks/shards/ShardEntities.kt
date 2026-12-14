/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.esphome.ActionCall
import dev.glassworks.esphome.ApiAction
import dev.glassworks.esphome.ApiEntity
import dev.glassworks.esphome.EntityCategory
import dev.glassworks.esphome.NumberEntity
import dev.glassworks.esphome.SelectEntity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.esphome.TextEntity
import dev.glassworks.shard.Setting
import dev.glassworks.shard.SettingEntity
import dev.glassworks.shard.format.ShardManifest

/**
 * A shard's entities on the panel's ESPHome device, under the rules panes follow (pane API README, "Entities"):
 * every object id in the shard's namespace `shard_<id>_`, none twice, and at most [MAX_PRIMARY] uncategorised ones.
 * Actions ([ApiAction]) don't count toward that cap: Home Assistant lists them as actions, not on the device's page. Every
 * action a shard adds answers only the Home Assistant that holds the panel's API key ([ApiEntity.authOnly]), whatever
 * the shard set: a shard's action can make the panel do things (place a call), so nobody else on the network may run it.
 * The device publishes Core's own action in front of each one, auth-only, so the shard can't change that later.
 * A shard that breaks a rule is refused ([Refused]): it's that shard that stops, never the panel.
 */
object ShardEntities {
    /** The most uncategorised entities one shard may add: the rest go under Configuration or Diagnostic. */
    const val MAX_PRIMARY = 5

    /** Why a shard's entities were refused. */
    class Refused(message: String) : IllegalStateException(message)

    /** [entities] of shard [id], checked, each action behind Core's own auth-only one. Throws [Refused]. */
    fun check(id: String, entities: List<ApiEntity>): List<ApiEntity> {
        val prefix = ShardManifest.entityPrefix(id)
        val seen = HashSet<String>()
        for (e in entities) {
            if (!e.objectId.startsWith(prefix) || e.objectId.length == prefix.length) {
                throw Refused("$id: entity ${e.objectId.take(60)} isn't in its namespace, $prefix")
            }
            if (!seen.add(e.objectId)) throw Refused("$id: two entities share the object id ${e.objectId}")
        }
        val primary = entities.count { it.category == EntityCategory.NONE && it !is ApiAction }
        if (primary > MAX_PRIMARY) {
            throw Refused("$id: $primary uncategorised entities, more than $MAX_PRIMARY: put settings under CONFIG and status under DIAGNOSTIC")
        }
        return entities.map { e -> if (e is ApiAction) guarded(e) else e }
    }

    /** Core's own action in front of the shard's [action]: the same name and arguments, auth-only for good. */
    private fun guarded(action: ApiAction): ApiAction =
        ApiAction(action.objectId, action.args, action.supportsResponse) { call -> action.invoke(ActionCall(action, call.args, call.returnResponse)) }
            .apply { authOnly = true }

    /**
     * What [items]' entities say, one line each: their kind, key, title, options or bounds and whether they're on by
     * default. When it changes, Home Assistant must list the entities again, even if no object id did.
     */
    fun definitions(items: List<Setting>): List<String> = items.mapNotNull { s ->
        when (s) {
            is Setting.Switch -> s.takeIf { it.entity != SettingEntity.NONE }?.let { "switch ${s.key} ${s.title} ${s.entity} ${s.default}" }
            is Setting.Text -> s.takeIf { it.entity != SettingEntity.NONE }?.let { "text ${s.key} ${s.title} ${s.entity} ${s.default}" }
            is Setting.Choice -> s.takeIf { it.entity != SettingEntity.NONE }
                ?.let { "select ${s.key} ${s.title} ${s.entity} ${s.default} ${s.options.joinToString("|") { o -> "${o.value}=${o.label}" }}" }
            is Setting.Number -> s.takeIf { it.entity != SettingEntity.NONE }
                ?.let { "number ${s.key} ${s.title} ${s.entity} ${s.min} ${s.max} ${s.step} ${s.unit} ${s.default}" }
            else -> null
        }
    }

    /**
     * The `CONFIG` entities for shard [id]'s settings that ask for one ([SettingEntity]): object id `shard_<id>_<key>`,
     * disabled in Home Assistant unless marked [SettingEntity.ENABLED], each reading and writing its value in [prefs].
     * [changed] runs after Home Assistant sets one.
     */
    fun forSettings(id: String, items: List<Setting>, prefs: SharedPreferences, changed: (key: String) -> Unit): List<ApiEntity> {
        val prefix = ShardManifest.entityPrefix(id)
        fun off(e: SettingEntity) = e != SettingEntity.ENABLED
        return items.mapNotNull { s ->
            when (s) {
                is Setting.Switch -> s.takeIf { it.entity != SettingEntity.NONE }?.let {
                    SwitchEntity(
                        prefix + s.key, s.title, category = EntityCategory.CONFIG, disabledByDefault = off(s.entity),
                        get = { prefs.getBoolean(s.key, s.default) },
                        set = { v -> prefs.edit().putBoolean(s.key, v).apply(); changed(s.key) },
                    )
                }
                is Setting.Text -> s.takeIf { it.entity != SettingEntity.NONE }?.let {
                    TextEntity(
                        prefix + s.key, s.title, category = EntityCategory.CONFIG, disabledByDefault = off(s.entity),
                        get = { prefs.getString(s.key, s.default) },
                        set = { v -> prefs.edit().putString(s.key, v).apply(); changed(s.key) },
                    )
                }
                is Setting.Choice -> s.takeIf { it.entity != SettingEntity.NONE }?.let {
                    SelectEntity(
                        prefix + s.key, s.title, category = EntityCategory.CONFIG, disabledByDefault = off(s.entity),
                        // The stable option values go over the wire. Only Manage and the panel show labels.
                        options = s.options.map { it.value },
                        get = { prefs.getString(s.key, s.default) },
                        set = { value ->
                            if (s.options.any { it.value == value }) {
                                prefs.edit().putString(s.key, value).apply(); changed(s.key)
                            }
                        },
                    )
                }
                is Setting.Number -> s.takeIf { it.entity != SettingEntity.NONE }?.let {
                    NumberEntity(
                        prefix + s.key, s.title, category = EntityCategory.CONFIG, disabledByDefault = off(s.entity),
                        min = s.min, max = s.max, step = s.step, unit = s.unit,
                        get = { prefs.getFloat(s.key, s.default) },
                        set = { v -> prefs.edit().putFloat(s.key, v.coerceIn(s.min, s.max)).apply(); changed(s.key) },
                    )
                }
                else -> null
            }
        }
    }
}
