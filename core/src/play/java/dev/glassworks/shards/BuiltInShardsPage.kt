/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import dev.glassworks.settings.settingsText

private val T = Catalog("play")
private val shardsText = Catalog("shards")

/**
 * The Google Play build's Shards page (#2483), the same on the panel and on Manage: the official shards that come with
 * this app ([BuiltInShards]), each with what it does and what it uses, and its On switch. Turning one on or off asks
 * first and restarts the app, as on the GitHub builds, since a shard starts only with the app. There's nothing to
 * install, update or remove: they arrive with each Play update.
 */
class BuiltInShardsPage(
    private val state: State,
    /** The crash sentinel: why one is off, and the pause notice. Made only when the page needs it. */
    private val sentinel: () -> ShardSentinel,
    /** A running shard's status line, by its id (#2492); none in a test that leaves it out. */
    private val status: (String) -> ShardStatusLine.Line? = { null },
    /** Whether a shard has a settings page now. */
    private val configurable: (String) -> Boolean = { false },
    /** Restarts the app once the answer has gone out. */
    private val restart: () -> Unit,
) {
    /** Which built-in shards are on: none until the owner turns one on. */
    class State(private val prefs: SharedPreferences) {
        fun on(id: String): Boolean = prefs.getBoolean(id, false)

        internal fun enabledIds(sentinel: ShardSentinel): Set<String> {
            val ids = BuiltInShards.ALL.mapTo(sortedSetOf()) { it.id }
            sentinel.recoverOnce(ids) { set(it, true) }
            return ids.filterTo(sortedSetOf(), ::on)
        }

        /** Saves shard [id] on or off; whether it was saved. */
        fun set(id: String, on: Boolean): Boolean = prefs.edit().putBoolean(id, on).commit()
    }

    fun section(): SettingsSection {
        val paused = runCatching { sentinel().paused }.getOrNull()
        val items = listOfNotNull(
            SettingsItem.Note { T("play.shards.intro") },
            paused?.let { why -> SettingsItem.Status({ ShardLines.pausedNotice(why) }, ok = { false }, problem = { true }) },
        ) + BuiltInShards.ALL.map(::shard)
        return SettingsSection(ID, settingsText("settings.shards.title"), items)
    }

    private fun shard(b: BuiltInShards.BuiltIn): SettingsItem {
        val id = b.id
        return SettingsItem.Group(settingsText("settings.shards.nameVersion", "name" to b.name, "version" to b.version), listOfNotNull(
            ShardLines.status { status(id) },
            if (state.on(id) && configurable(id)) SettingsItem.Link(shardsText("shards.add.configure", "name" to b.name), "", section = "shard_$id") else null,
            SettingsItem.Note { T("play.shards.description.${id}").takeUnless { it == "play.shards.description." + id }.orEmpty() },
            SettingsItem.Info(title = { settingsText("settings.shards.publisher") }, detail = { T("play.shards.from") }),
            SettingsItem.Info(title = { settingsText("settings.shards.uses") }, detail = { ShardLines.uses(b.uses) }),
            SettingsItem.Switch(
                settingsText("settings.shards.on"),
                detail = runCatching { sentinel().offBecause(id) }.getOrNull()?.let(ShardLines::offLine)
                    ?: if (state.on(id)) settingsText("settings.shards.onHint") else settingsText("settings.shards.offHint"),
                value = { state.on(id) },
                confirm = { on ->
                    if (on) SettingsItem.Confirm(
                        settingsText("settings.shards.turnOn", "name" to b.name),
                        settingsText("settings.shards.turnOnDetail"),
                        settingsText("settings.shards.turnOnAction"),
                    ) else SettingsItem.Confirm(
                        settingsText("settings.shards.turnOff", "name" to b.name),
                        settingsText("settings.shards.turnOffDetail"),
                        settingsText("settings.shards.turnOffAction"),
                    )
                },
            ) { on, done ->
                // Restarts only once the change is saved: a start must find what the switch shows.
                if (!state.set(id, on)) return@Switch done(SettingsChange.CANT_NOW)
                if (on) runCatching { sentinel().forget(id) }
                done(null)
                restart()
            }.keyed(ENABLED),
        )).keyed(id)
    }

    companion object {
        /** The page's id: `/shards` on the Manage page, as on the GitHub builds. */
        const val ID = "shards"

        /** A shard's On switch, by copy key, as on the GitHub builds. */
        const val ENABLED = "enabled"
    }
}
