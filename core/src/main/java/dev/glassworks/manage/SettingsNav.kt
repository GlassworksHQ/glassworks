/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsSection
import dev.glassworks.settings.CoreSettings

/**
 * The settings sidebar, the same on the panel's menu and on the Manage page: Overview, then Panel (the
 * core's own sections), Panes (each with its state; the ones turned off fold under "Off · N"), then Shards (all of
 * them on one page, then each shard's own settings) and System (Log, Backup, Security, Vitro details, About). Only its foot differs: Done
 * on the panel, who is signed in on the Manage page.
 */
data class SettingsNav(val panel: List<Item>, val panes: List<Item>, val off: List<Item>, val system: List<Item>, val shards: List<Item> = emptyList()) {
    /** A row: a section's id and title, and a pane's state (null for the core's own). */
    data class Item(val id: String, val title: String, val state: PaneState? = null)

    companion object {
        /** The Overview's id, never a section's. */
        const val OVERVIEW = "overview"
        val shardsTitle: String get() = manageText("manage.nav.shards")
        /** The Shards page's row, first under [shardsTitle]: every installed shard (dev.glassworks.shards.ShardsPage). */
        val allShardsTitle: String get() = manageText("manage.nav.allShards")
        /** The pages under System, in their order: sections of the core's, or pages of a surface's own. */
        val SYSTEM = listOf("log", ManagePages.BACKUP, "security", CoreSettings.VITRO_DETAILS, "about")
    }
}

/**
 * The sidebar from the panel's [sections] and its [panes] (each from its section, [paneRow]). [systemPages]:
 * System pages a surface has besides the sections (the Manage page's Backup and Security), titled by id.
 */
fun settingsNav(sections: List<SettingsSection>, panes: List<PaneRow>, systemPages: Map<String, String> = emptyMap()): SettingsNav {
    val paneIds = panes.mapNotNull { it.sectionId }.toSet()
    val (shards, core) = sections.filter { it.id !in paneIds }.partition { it.id.startsWith("shard_") }
    val (off, on) = panes.partition { it.state.kind == PaneState.Kind.OFF }
    fun item(p: PaneRow) = SettingsNav.Item(p.sectionId ?: p.id, p.title, p.state)
    return SettingsNav(
        panel = core.filter { it.id !in SettingsNav.SYSTEM && it.id != SHARDS_PAGE }.map { SettingsNav.Item(it.id, it.title) },
        shards = listOfNotNull(core.firstOrNull { it.id == SHARDS_PAGE }?.let { SettingsNav.Item(it.id, SettingsNav.allShardsTitle) }) +
            shards.map { SettingsNav.Item(it.id, it.title) },
        panes = on.map(::item),
        off = off.map(::item),
        system = SettingsNav.SYSTEM.mapNotNull { id -> core.firstOrNull { it.id == id }?.let { SettingsNav.Item(id, it.title) } ?: systemPages[id]?.let { SettingsNav.Item(id, it) } },
    )
}

/** The Shards page's id (shared with the host): not a shard's own section, which starts with `shard_`. */
internal const val SHARDS_PAGE = "shards"

/** "5 on · 1 off", over the Overview's panes. */
fun panesSummary(panes: List<PaneRow>): String {
    val off = panes.count { it.state.kind == PaneState.Kind.OFF }
    return if (off == 0) manageText("manage.overview.on", "count" to panes.size)
    else manageText("manage.overview.summary", "on" to panes.size - off, "off" to off)
}

/** The Overview's buttons, in their order, with what each says once started. Both surfaces offer these; Reboot is the Manage page's, behind the panel's code. */
enum class OverviewAction(val key: String, private val button: () -> String, private val notice: () -> String, val run: (PanelActions) -> String?) {
    RELOAD("reload", { manageText("manage.overview.reload") }, { manageText("manage.overview.reloadStarted") }, PanelActions::reloadDashboard),
    RESTART("restart", { manageText("manage.overview.restart") }, { manageText("manage.overview.restartStarted") }, PanelActions::restartApp),
    UPDATE("update", { manageText("manage.overview.update") }, { manageText("manage.overview.updateStarted") }, PanelActions::checkForUpdates);

    val label: String get() = button()
    val started: String get() = notice()

    /** What the button's answer says: [started], or that [actions] has to wait with it. */
    fun started(actions: PanelActions): String =
        if (this == RESTART && actions.restartWaits) manageText("manage.overview.restartWaits") else started
}
