/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import dev.glassworks.i18n.Catalog
import dev.glassworks.manage.ManageBackup
import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.keyed
import dev.glassworks.settings.settingsText
import dev.glassworks.shard.format.ShardKey

/**
 * The Shards page (#940, docs/design/shards/README.md, "Installing, updating, removing"), the same on the panel and on
 * the Manage page: each installed shard with its publisher, what it uses, its On switch and Remove; and,
 * when the crash sentinel turned shards off, why.
 *
 * A shard loads, or stops, only when the app starts, so turning one on or off, or removing one that's on, restarts the
 * app ([restart]); the question before it says so. Uploads and links are the Manage page's alone
 * ([dev.glassworks.manage.ManageShards]): they need a live-verified Home Assistant administrator there. Removing needs
 * the same on the Manage page ([SettingsItem.Action.needsCode], [SettingsItem.Action.needsHomeAssistant]);
 * on the panel, whoever stands at it confirms.
 *
 * Made again each time the page is read: it reads the store's preferences and each shard's manifest then, never at start.
 */
class ShardsPage(
    private val host: ShardHost,
    /** Whether a key is one of Glassworks' own ([OfficialShards]); a test passes its own. */
    private val official: (ShardKey) -> Boolean = OfficialShards::isOfficial,
    /** "Add a shard": the official shards this panel can install (#2483); none in a test that leaves it out. */
    private val catalog: CatalogPage? = null,
    /** A running shard's status line, by its id (#2492); none in a test that leaves it out. */
    private val status: (String) -> ShardStatusLine.Line? = { null },
    private val configurable: (String) -> Boolean = { false },
    /** Restarts the app once the answer has gone out (the Overview's Restart app). */
    private val restart: () -> Unit,
) {
    fun section(): SettingsSection {
        val store = host.store
        val shards = store.ids().mapNotNull { id -> store.installed(id) }
        val paused = host.paused
        val hasCatalog = catalog?.hasEntries == true
        val items = listOfNotNull(
            SettingsItem.Note { "${settingsText("settings.shards.beta")} $TRUST" },
            paused?.let { why -> SettingsItem.Status({ pausedNotice(why) }, ok = { false }, problem = { true }) },
            // "Install one on the Manage page" only when the page itself offers none.
            if (shards.isEmpty() && !hasCatalog) SettingsItem.Note { settingsText("settings.shards.none") } else null,
        ) + shards.map(::shard)
        val title = settingsText("settings.shards.title")
        return SettingsSection(ID, title, catalog?.items(items) ?: items,
            heading = if (shards.isEmpty() && hasCatalog) T("shards.add.heading") else title)
    }

    /** One shard's rows, under its name and version, keyed by its id so the Manage page finds them in any language. */
    private fun shard(s: ShardStore.Installed): SettingsItem {
        val m = s.manifest
        val id = m.id
        val name = m.name
        return SettingsItem.Group(settingsText("settings.shards.nameVersion", "name" to name, "version" to m.version), listOfNotNull(
            ShardLines.status { status(id) },
            if (s.enabled && configurable(id)) SettingsItem.Link(T("shards.add.configure", "name" to name), "", section = "shard_$id") else null,
            SettingsItem.Info(
                title = { settingsText("settings.shards.publisher") },
                detail = { publisherLine(m.publisher, s.publisher, official = official) },
            ),
            SettingsItem.Info(title = { settingsText("settings.shards.uses") }, detail = { uses(m.uses) }),
            SettingsItem.Switch(
                settingsText("settings.shards.on"),
                detail = host.offBecause(id)?.let(::offLine) ?: if (s.enabled) settingsText("settings.shards.onHint") else settingsText("settings.shards.offHint"),
                value = { id in host.store.enabledIds() },
                restartsApp = true,
                confirm = { on ->
                    if (on) SettingsItem.Confirm(
                        settingsText("settings.shards.turnOn", "name" to name),
                        "${settingsText("settings.shards.turnOnDetail")} $TRUST",
                        settingsText("settings.shards.turnOnAction"),
                    ) else SettingsItem.Confirm(
                        settingsText("settings.shards.turnOff", "name" to name),
                        settingsText("settings.shards.turnOffDetail"),
                        settingsText("settings.shards.turnOffAction"),
                    )
                },
            ) { on, done ->
                if (host.store.installed(id) == null) done(settingsText("settings.shards.gone"))
                // Restarts only once the change is saved: a start must find what the switch shows.
                else if (if (on) host.turnOn(id) else host.turnOff(id)) {
                    done(null)
                    if (!ManageBackup.restoring) restart()
                } else done(SettingsChange.CANT_NOW)
            }.keyed(ENABLED),
            SettingsItem.Action(
                settingsText("settings.shards.remove"),
                detail = { settingsText("settings.shards.removeHint") },
                label = settingsText("settings.shards.removeLabel"),
                confirm = SettingsItem.Confirm(
                    settingsText("settings.shards.removeTitle", "name" to name),
                    settingsText("settings.shards.removeDetail"),
                    settingsText("settings.shards.removeAction"),
                ),
                needsCode = true,
                needsHomeAssistant = true,
            ) { done ->
                when (host.remove(id)) {
                    null -> done(SettingsChange.CANT_NOW)
                    false -> done(null)
                    // A running shard goes when the app starts again, before it loads: never from under itself.
                    true -> { done(null); restart() }
                }
            }.keyed(REMOVE),
        )).keyed(id)
    }

    companion object {
        private val T = Catalog("shards")

        /**
         * Who signed a shard, by its key: "From Glassworks" for one of Glassworks' own ([OfficialShards]), else the
         * manifest's publisher, said not to be signed by Glassworks when it names Glassworks anyway. Only untrusted uploads show a fingerprint.
         */
        fun publisherLine(publisher: String, key: ShardKey, upload: Boolean = false, official: (ShardKey) -> Boolean): String = when {
            official(key) -> settingsText("settings.shards.official")
            !upload && OfficialShards.claimsGlassworks(publisher) -> T("shards.add.unverified", "publisher" to publisher)
            !upload -> publisher
            OfficialShards.claimsGlassworks(publisher) ->
                settingsText("settings.shards.publisherClaims", "publisher" to publisher, "fingerprint" to key.fingerprint)
            else -> settingsText("settings.shards.publisherKey", "publisher" to publisher, "fingerprint" to key.fingerprint)
        }

        /** What a shard says it uses, in words ([ShardLines.uses]). */
        fun uses(list: List<String>): String = ShardLines.uses(list)

        /** The page's id: `/shards` on the Manage page. */
        const val ID = "shards"

        /** A shard's On switch, by copy key. */
        const val ENABLED = "enabled"

        /** A shard's Remove, by copy key. */
        const val REMOVE = "remove"

        /** The design's one sentence ([ShardLines.TRUST]). */
        val TRUST: String get() = ShardLines.TRUST

        /** The page's line when the sentinel paused the shards ([ShardLines.pausedNotice]). */
        fun pausedNotice(why: String): String = ShardLines.pausedNotice(why)

        /** A shard's line under its switch when the sentinel turned it off ([ShardLines.offLine]). */
        fun offLine(why: String): String = ShardLines.offLine(why)
    }
}
