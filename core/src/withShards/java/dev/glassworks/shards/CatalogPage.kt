/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import android.content.pm.PackageManager
import dev.glassworks.PanelExtensions.Offer
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.copyKey
import dev.glassworks.pane.keyed
import dev.glassworks.settings.ShardCatalogRows
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPanel
import java.io.InputStream

private val T = Catalog("shards")

/**
 * "Add a shard" (#2483): the official shards from the catalog ([OfficialCatalog]), each with what it is and what it
 * uses, and what this panel can do about it: install it, update it, nothing (it's installed), or why it can't run here.
 * The same rows on the panel's Shards page and on Manage's, as the rest of [ShardsPage]. Installing asks first on both;
 * on Manage it also needs a Home Assistant administrator. Neither asks for the code the panel shows, so that one person
 * can add a shard to every panel from All panels (maintainer, 2026-12-24): the catalog's pinned SHA-256 and Glassworks'
 * key are the trust. An upload or a link has neither, and does ask ([dev.glassworks.manage.ManageShards]).
 *
 * An entry not released yet ([OfficialCatalog.Entry.gwp] null) is a preview with no install action.
 */
class CatalogPage(
    private val catalog: OfficialCatalog,
    private val store: ShardStore,
    private val installer: CatalogInstaller,
    /** What this panel offers a shard: its SDK and Android versions and its ABI. */
    private val panel: ShardPanel,
    private val restart: () -> Unit = {},
    /** Card artwork for each official shard: bundled first, else cached from the hosted catalog. */
    private val artwork: (String) -> InputStream? = ShardCatalogRows::bundledArtwork,
    /** Whether this panel has a piece of hardware a shard may need ([OfficialCatalog.REQUIRES]). */
    private val has: (String) -> Boolean,
) {
    private fun description(e: OfficialCatalog.Entry): String = when (e.id) {
        "photos" -> T("shards.add.description.photos")
        "intercom" -> T("shards.add.description.intercom")
        "gestures" -> T("shards.add.description.gestures")
        "nowplaying" -> T("shards.add.description.nowplaying")
        "mcp" -> T("shards.add.description.mcp")
        else -> e.description
    }

    private fun available(): List<OfficialCatalog.Entry> {
        val taken = store.ids() + store.removing()
        return catalog.entries.filter { it.gwp != null && it.id !in taken && cantRun(it, panel, has) == null }
    }

    fun offers() = available().map { Offer(it.id, it.name, description(it), it.uses, it.publisher) }

    /** Validate the whole selection before downloading anything. Setup restarts after closing its channel. */
    fun installAndEnable(ids: List<String>, done: (String?) -> Unit) {
        val byId = available().associateBy { it.id }
        if (ids.distinct().size != ids.size || !byId.keys.containsAll(ids)) return done(T("shards.add.unavailable"))
        installer.install(ids.map(byId::getValue), update = false, restart = {}, done = done)
    }

    val hasEntries get() = catalog.entries.isNotEmpty()

    fun items(remaining: List<SettingsItem> = emptyList()): List<SettingsItem> {
        if (catalog.entries.isEmpty()) return remaining
        val cards = catalog.entries.map { e ->
            ShardCatalogRows.Card(
                e.id, e.name,
                SettingsItem.Note { description(e) },
                SettingsItem.Info(title = { T("shards.add.uses") }, detail = { ShardsPage.uses(e.uses) }),
                state(e),
                working = { installer.working == e.id },
                artworkProvider = { artwork(e.id) },
            )
        }
        val intro = SettingsItem.Note {
            if (cards.any { it.state.copyKey == INSTALL }) "${T("shards.add.intro")} ${T("shards.add.installHint")}"
            else T("shards.add.intro")
        }
        return ShardCatalogRows(intro, cards, remaining)
    }

    /** What the panel can do about [e] now. */
    private fun state(e: OfficialCatalog.Entry): SettingsItem {
        cantRun(e, panel, has)?.let { why -> return SettingsItem.Info(title = { T("shards.add.cantRun") }, detail = { why }, fixable = { false }) }
        val installed = store.installed(e.id)
        if (installed != null && installed.publisher.fingerprint != e.key) {
            return SettingsItem.Info(title = { T("shards.add.otherKey") }, detail = { T("shards.add.otherKeyDetail") })
        }
        if (installed != null && ShardManifest.compareVersions(e.version, installed.manifest.version) <= 0) {
            return SettingsItem.Info(title = { T("shards.add.installed") }, detail = { T("shards.add.installedVersion", "version" to installed.manifest.version) })
        }
        if (e.gwp == null) return SettingsItem.Info(title = { T("shards.add.notReleased") }, detail = { "" })
        val update = installed != null
        // Named with its version: All panels sends it back, so what installs is what the person saw.
        val title = if (update) T("shards.add.updateRow", "name" to e.name, "version" to e.version)
            else T("shards.add.installRow", "name" to e.name, "version" to e.version)
        return SettingsItem.Action(
            title,
            detail = {
                when {
                    installer.working == e.id -> T("shards.add.working")
                    update -> T("shards.add.updateHint", "version" to installed.manifest.version)
                    else -> ""
                }
            },
            label = if (update) T("shards.add.update") else T("shards.add.install"),
            confirm = if (update) SettingsItem.Confirm(
                T("shards.add.updateTitle", "name" to e.name, "version" to e.version),
                "${T("shards.add.updateDetail")} ${ShardsPage.TRUST}",
                T("shards.add.update"),
            ) else SettingsItem.Confirm(
                T("shards.add.installTitle", "name" to e.name),
                "${T("shards.add.installDetail")} ${ShardsPage.TRUST}",
                T("shards.add.install"),
            ),
            // On Manage: a Home Assistant administrator. On the panel: the question.
            needsHomeAssistant = true,
        ) { done -> installer.install(listOf(e), update, restart, done) }.keyed(if (update) UPDATE else INSTALL)
    }

    companion object {
        /** What [context]'s device has of the hardware a shard may need ([OfficialCatalog.REQUIRES]), as Android says. */
        fun hardware(context: Context): (String) -> Boolean {
            val pm = context.packageManager
            val seen = java.util.concurrent.ConcurrentHashMap<String, Boolean>(4)
            return { what ->
                seen[what] ?: when (what) {
                    "microphone" -> pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
                    "speaker" -> pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_OUTPUT)
                    "camera" -> pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                    TOUCHSCREEN -> context.resources.configuration.touchscreen != android.content.res.Configuration.TOUCHSCREEN_NOTOUCH
                    else -> false
                }.also { seen[what] = it }
            }
        }

        private const val TOUCHSCREEN = "touchscreen"

        /** Useless without a touchscreen. Here and not in the catalog's `requires`: apps in use refuse an entry that names hardware they don't know. */
        private val NEEDS_TOUCH = setOf("gestures")

        /** An entry's Install and Update, by copy key. */
        const val INSTALL = "install"
        const val UPDATE = "update"

        /**
         * Why this [panel] can't run [e], in its words, or null when it can: the checks a package gets on install
         * ([dev.glassworks.shard.format.ShardPackage.installableOn]), then the hardware it needs ([has]).
         */
        fun cantRun(e: OfficialCatalog.Entry, panel: ShardPanel, has: (String) -> Boolean): String? =
            cantRun(e.apiVersion, e.minSdk, e.abis, e.requires, panel, has)
                ?: if (e.id in NEEDS_TOUCH && !has(TOUCHSCREEN)) T("shards.add.needsTouch") else null

        /** Why this [panel] can't run a shard with these requirements, in its words, or null when it can. */
        fun cantRun(
            apiVersion: Int,
            minSdk: Int,
            abis: List<String>,
            requires: List<String>,
            panel: ShardPanel,
            has: (String) -> Boolean,
        ): String? = when {
            apiVersion > panel.apiVersion -> T("shards.add.newerApp")
            minSdk > panel.sdkInt -> T("shards.add.newerAndroid")
            abis.isNotEmpty() && panel.abi !in abis -> T("shards.add.abi")
            "microphone" in requires && !has("microphone") -> T("shards.add.needsMicrophone")
            "speaker" in requires && !has("speaker") -> T("shards.add.needsSpeaker")
            "camera" in requires && !has("camera") -> T("shards.add.needsCamera")
            else -> null
        }
    }
}
