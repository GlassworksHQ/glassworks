/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.SharedPreferences
import dev.glassworks.i18n.Catalog
import dev.glassworks.manage.ManageBackup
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
    /**
     * Which built-in shards are on: none until the owner turns one on. And what the owner agreed each may use then: an app
     * update can bring one that wants more, and it gets that only after a yes, as the GitHub builds install such a version
     * only from this page. [own]: a shard's settings, for what a switch of its own turns on.
     */
    class State(private val prefs: SharedPreferences, private val own: (String) -> SharedPreferences? = { null }) {
        fun on(id: String): Boolean = prefs.getBoolean(id, false)

        /** Whether [b] may use [use]: agreed to here, or by turning on the shard's own switch for it. */
        fun agreed(b: BuiltInShards.BuiltIn, use: String): Boolean =
            use in agreedTo(b) || b.switches[use]?.let { own(b.id)?.getBoolean(it, false) } == true

        /** What [b] wants and doesn't get yet. */
        fun waiting(b: BuiltInShards.BuiltIn): List<String> = b.uses.filterNot { agreed(b, it) }

        private fun agreedTo(b: BuiltInShards.BuiltIn): Collection<String> = prefs.getStringSet(AGREED + b.id, null) ?: b.usedBefore ?: b.uses

        /** The owner turned [b] on, with all it uses in front of them, or off. */
        fun turn(b: BuiltInShards.BuiltIn, on: Boolean): Boolean =
            prefs.edit().putBoolean(b.id, on).apply { if (on) putStringSet(AGREED + b.id, b.uses.toSet()) }.commit()

        /** The owner agreed to all [b] uses. */
        fun agree(b: BuiltInShards.BuiltIn): Boolean = prefs.edit().putStringSet(AGREED + b.id, b.uses.toSet()).commit()

        /** A factory reset. */
        fun forget(id: String): Boolean = prefs.edit().remove(id).remove(AGREED + id).commit()

        /** One that was on before this was written down: it stays what it was, whatever a later version wants. */
        private fun writeDown(ids: Set<String>) {
            val new = ids.filterNot { prefs.contains(AGREED + it) }.mapNotNull(BuiltInShards::named).ifEmpty { return }
            prefs.edit().apply { for (b in new) putStringSet(AGREED + b.id, agreedTo(b).toSet()) }.commit()
        }

        internal fun enabledIds(sentinel: ShardSentinel): Set<String> {
            val ids = BuiltInShards.ALL.mapTo(sortedSetOf()) { it.id }
            sentinel.recoverOnce(ids) { set(it, true) }
            return ids.filterTo(sortedSetOf(), ::on).also(::writeDown)
        }

        /** Saves shard [id] on or off, as the crash sentinel does: nobody agreed to anything. Whether it was saved. */
        fun set(id: String, on: Boolean): Boolean = prefs.edit().putBoolean(id, on).commit()

        private companion object { const val AGREED = "agreed." }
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
            state.waiting(b).takeIf { it.isNotEmpty() && state.on(id) }?.let { more(b, ShardLines.uses(it)) },
            SettingsItem.Switch(
                settingsText("settings.shards.on"),
                detail = runCatching { sentinel().offBecause(id) }.getOrNull()?.let(ShardLines::offLine)
                    ?: if (state.on(id)) settingsText("settings.shards.onHint") else settingsText("settings.shards.offHint"),
                value = { state.on(id) },
                restartsApp = true,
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
                if (!state.turn(b, on)) return@Switch done(SettingsChange.CANT_NOW)
                if (on) runCatching { sentinel().forget(id) }
                done(null)
                if (!ManageBackup.restoring) restart()
            }.keyed(ENABLED),
        )).keyed(id)
    }

    /** This version wants [uses] as well. It restarts the app, as turning a shard on does: some of it a shard gets only at its start. */
    private fun more(b: BuiltInShards.BuiltIn, uses: String) = SettingsItem.Action(
        T("play.shards.more", "uses" to uses), { T("play.shards.moreDetail", "name" to b.name) }, T("play.shards.allow"),
        confirm = SettingsItem.Confirm(
            T("play.shards.allowAsk", "name" to b.name, "uses" to uses), T("play.shards.allowDetail"), T("play.shards.allow"),
        ),
    ) { done ->
        if (!state.agree(b)) return@Action done(SettingsChange.CANT_NOW)
        done(null)
        restart()
    }.keyed("allow")

    companion object {
        /** The page's id: `/shards` on the Manage page, as on the GitHub builds. */
        const val ID = "shards"

        /** A shard's On switch, by copy key, as on the GitHub builds. */
        const val ENABLED = "enabled"
    }
}
