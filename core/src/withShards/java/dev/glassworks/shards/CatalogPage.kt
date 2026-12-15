/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.content.Context
import android.content.pm.PackageManager
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.keyed
import dev.glassworks.shard.format.ShardManifest
import dev.glassworks.shard.format.ShardPanel

private val T = Catalog("shards")

/**
 * "Add a shard" (#2483): the official shards from the catalog ([OfficialCatalog]), each with what it is and what it
 * uses, and what this panel can do about it: install it, update it, nothing (it's installed), or why it can't run here.
 * The same rows on the panel's Shards page and on Manage's, as the rest of [ShardsPage]. Installing asks first on both;
 * on Manage it also needs a Home Assistant administrator and the code the panel shows, as removing a shard does. The
 * panel itself asks only the question, as turning a shard on does: the catalog's pinned SHA-256 and Glassworks' key
 * are the trust.
 *
 * An entry not released yet ([OfficialCatalog.Entry.gwp] null) isn't shown: there's nothing to install.
 */
class CatalogPage(
    private val catalog: OfficialCatalog,
    private val store: ShardStore,
    private val installer: CatalogInstaller,
    /** What this panel offers a shard: its SDK, Glassworks and Android versions and its ABI. */
    private val panel: ShardPanel,
    /** Whether this panel has a piece of hardware a shard may need ([OfficialCatalog.REQUIRES]). */
    private val has: (String) -> Boolean,
) {
    /** The rows, after the installed shards; none when the catalog offers nothing. */
    fun items(): List<SettingsItem> {
        val entries = catalog.entries.filter { it.gwp != null }
        if (entries.isEmpty()) return emptyList()
        return listOf(SettingsItem.Note { T("shards.add.intro") }) + entries.map(::entry)
    }

    private fun entry(e: OfficialCatalog.Entry): SettingsItem {
        val rows = mutableListOf<SettingsItem>(
            SettingsItem.Note { T("shards.add.description.${e.id}").takeUnless { it == "shards.add.description.${e.id}" } ?: e.description },
            SettingsItem.Info(title = { T("shards.add.uses") }, detail = { ShardsPage.uses(e.uses) }),
        )
        rows += state(e)
        return SettingsItem.Group(T("shards.add.nameFrom", "name" to e.name), rows).keyed("$KEY${e.id}")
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
        val update = installed != null
        // Named, as the code the panel shows for it on Manage says what it's for.
        val title = if (update) T("shards.add.updateRow", "name" to e.name, "version" to e.version)
            else T("shards.add.installRow", "name" to e.name, "version" to e.version)
        return SettingsItem.Action(
            title,
            detail = {
                when {
                    installer.working == e.id -> T("shards.add.working")
                    update -> T("shards.add.updateHint", "version" to installed!!.manifest.version)
                    else -> T("shards.add.installHint")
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
            // On Manage: a Home Assistant administrator, and the code the panel shows. On the panel: the question.
            needsCode = true,
            needsHomeAssistant = true,
        ) { done -> installer.install(e, done) }.keyed(if (update) UPDATE else INSTALL)
    }

    companion object {
        /** What [context]'s device has of the hardware a shard may need ([OfficialCatalog.REQUIRES]), as Android says. */
        fun hardware(context: Context): (String) -> Boolean {
            val pm = context.packageManager
            return { what ->
                when (what) {
                    "microphone" -> pm.hasSystemFeature(PackageManager.FEATURE_MICROPHONE)
                    "speaker" -> pm.hasSystemFeature(PackageManager.FEATURE_AUDIO_OUTPUT)
                    "camera" -> pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                    else -> false
                }
            }
        }

        /** An entry's group, by copy key: `catalog:<id>`. */
        const val KEY = "catalog:"

        /** An entry's Install and Update, by copy key. */
        const val INSTALL = "install"
        const val UPDATE = "update"

        /**
         * Why this [panel] can't run [e], in its words, or null when it can: the checks a package gets on install
         * ([dev.glassworks.shard.format.ShardPackage.installableOn]), then the hardware it needs ([has]).
         */
        fun cantRun(e: OfficialCatalog.Entry, panel: ShardPanel, has: (String) -> Boolean): String? = when {
            e.apiVersion > panel.apiVersion || ShardManifest.compareVersions(e.minApp, panel.appVersion) > 0 -> T("shards.add.newerApp")
            e.minSdk > panel.sdkInt -> T("shards.add.newerAndroid")
            e.abis.isNotEmpty() && panel.abi !in e.abis -> T("shards.add.abi")
            "microphone" in e.requires && !has("microphone") -> T("shards.add.needsMicrophone")
            "speaker" in e.requires && !has("speaker") -> T("shards.add.needsSpeaker")
            "camera" in e.requires && !has("camera") -> T("shards.add.needsCamera")
            else -> null
        }
    }
}
