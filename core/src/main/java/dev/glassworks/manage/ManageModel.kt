/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.SettingsSection
import dev.glassworks.pane.paneState
import dev.glassworks.screen.ScreenHistory
import dev.glassworks.theme.Themes

/**
 * One status tile on the Overview: a label, the value with its dot, and a line under it. [href]: the tile
 * opens a page (one of the QR flows, e.g. `/signin` while the panel isn't signed in). [inFile]: [value] names something of
 * the home, a Wi-Fi network: what the diagnostics file says in its place. [trouble]: the Overview's headline while this is a
 * [Tone.PROBLEM], when "needs a look" isn't it (the panel is already on it).
 */
data class Tile(val label: String, val value: String, val detail: String, val tone: Tone?, val href: String? = null, val inFile: String? = null, val trouble: String? = null, val note: String? = null) {
    enum class Tone { OK, WORKING, PROBLEM, OFF }
}

/**
 * A pane on the Overview and in the nav: its [state] and the line under its name. [links]: pages its own
 * page points to (label to path), such as the radio's Thread join on the QR pages.
 */
data class PaneRow(val id: String, val title: String, val state: PaneState, val sectionId: String?, val links: List<Pair<String, String>> = emptyList())

/**
 * A pane's row from its settings section, the one the panel's menu draws ([dev.glassworks.pane.paneSections]):
 * the section's title, Off while its on/off (#67, [SettingsSection.master]) is off, else Can't run while
 * [SettingsSection.unavailable] says why. Off wins: a pane that is off offers nothing, also where it couldn't
 * run anyway (the radio without the root helper). Otherwise [running] says what the pane is doing ("Wake word …"); when the
 * frame can't say, the row reads On with the switch's line under it. No section: the id in words, state unknown.
 */
fun paneRow(id: String, section: SettingsSection?, links: List<Pair<String, String>> = emptyList(), running: () -> PaneState? = { section?.status?.invoke() }): PaneRow {
    val title = section?.title ?: id.replace('-', ' ').replaceFirstChar { it.uppercase() }
    // The same state, and chip, as the panel's rail ([paneState], #243).
    val state = paneState(section, running)
    // A pane that is off offers nothing to do until it is on again.
    return PaneRow(id, title, state, section?.id, if (state.kind == PaneState.Kind.OFF) emptyList() else links)
}

/** Physical screen pixel dimensions and density of the panel, for layout/preview tools. */
data class PanelDisplay(val widthPx: Int, val heightPx: Int, val density: Float, val densityDpi: Int)

/** Everything the Manage page shows about the panel now. Read on each page load, off the main thread. */
data class PanelStatus(
    /** What people call the panel in Home Assistant, where the app knows; else "Glassworks Panel". Only for a signed-in browser. */
    val name: String,
    /** The frame's name in words ("S1 Plus"). */
    val frame: String,
    /** The app's version as people see it ("0.4.3", or "0.4.3 · test build 28c157d"). */
    val version: String,
    /** How long the app has run (since its process started), not the device. */
    val uptimeMs: Long,
    /** The HA address the panel uses, or null when it has none yet. */
    val haBase: String?,
    val tiles: List<Tile>,
    val panes: List<PaneRow>,
    /** Every settings section in the panel's order (`settingsOrder`). */
    val sections: List<SettingsSection>,
    /** Lines for About, as label to value. */
    val about: List<Pair<String, String>>,
    /** The legacy build's frozen engine (Engine.lockedDown): the Overview shows a Legacy chip that says what it can't do (#29). */
    val legacy: Boolean = false,
    /** The picked theme: Manage's lamp and switches are lit in its colors, as the panel's own are. */
    val theme: Themes.Theme = Themes.GLASSWORKS,
    /** How many times as wide as it is high the panel's glass is: the Overview's drawing has its shape. */
    val aspect: Float = WIDE,
    /** Exact Git commit SHA baked into this build (or `""` when unavailable). */
    val gitCommit: String = "",
    /** Screen pixel dimensions and density, when known. */
    val display: PanelDisplay? = null,
    /** By section, what only the API, a backup and a copy to another panel see ([dev.glassworks.settings.CoreSettings.apiRows]). */
    val apiRows: Map<String, List<SettingsItem>> = emptyMap(),
    /** What the screen did lately, newest first, for the Screen page; null without one. */
    val screenDid: List<ScreenHistory.Entry>? = null,
) {
    companion object {
        /** The S1's glass, 1440 by 720. */
        const val WIDE = 2f
    }
}

/** The actions the Overview offers. Each returns null when it was started, else why not, in words. */
interface PanelActions {
    fun reloadDashboard(): String?
    fun restartApp(): String?
    /** [restartApp] has to let something finish first. */
    val restartWaits: Boolean get() = false
    /** Null when the frame can't reboot from the app; the button is left out then. */
    val canReboot: Boolean
    fun reboot(): String?
    fun checkForUpdates(): String?

    /** [checkForUpdates], and [done] gets what it found, in words, on any thread: for the panel, which stays on the page. */
    fun checkForUpdates(done: (String) -> Unit): String? = checkForUpdates()

    /** An update is there and this panel can install it itself: [installUpdate] does, as Home Assistant's update card. */
    val canInstallUpdate: Boolean get() = false
    fun installUpdate(): String? = null

    /** A frame update is there and this panel can install it itself: [installFrameUpdate] does, as Home Assistant's Frame update card. */
    val canInstallFrameUpdate: Boolean get() = false
    fun installFrameUpdate(): String? = manageText("manage.overview.noUpdates")

    /** Whether `/setup` pairing over the network can be opened and closed from here. */
    val canControlSetup: Boolean get() = false
    fun openSetup(): String? = manageText("manage.error.notFound")
    fun closeSetup(): String? = manageText("manage.error.notFound")
}

/** What the Manage server asks the app. */
interface ManageHost {
    /** "Glassworks Panel", for any browser, signed in or not: never the name [status] may have. Cheap. */
    val name: String

    /**
     * The device's model as the panel gives it to Home Assistant ("Panel Hub S1 Plus (Glassworks)"), for a page on
     * another panel to match against Home Assistant's device registry before it sends a token ([ManageApi.HELLO]).
     * Cheap. "" when the app doesn't say.
     */
    val model: String get() = ""
    fun status(): PanelStatus
    val actions: PanelActions
    /** The panel's diagnostics, as text, before redaction (the server redacts the whole file). */
    fun diagnostics(): String

    /**
     * Runs [f] where the panel's own settings menu changes settings (Android: the main thread), so a change
     * from the Manage page takes the same path as one made on the panel (#242). Called from a request's thread.
     */
    fun onMain(f: () -> Unit) = f()

    /** The panel's screen, to picture and to say which panel it is; null when the app has none to show. */
    val screen: PanelScreen? get() = null

    /** Whether the panel lets a browser control it. */
    val remoteControl: RemoteControl get() = RemoteControl.NEVER

    /** What the update service knows; null when it isn't running. */
    fun update(): PanelUpdate? = null

    /** Read only for the signed-in About page. */
    fun optimization(): dev.glassworks.update.OptimizationReport? = null
    fun optimize(): Boolean = false

    /** What the update service knows about a self-installing frame update; null when none applies. */
    fun frameUpdate(): PanelUpdate? = null

    /**
     * Structured status and redacted diagnostics for installed/running shards, keyed by shard id.
     * Empty where the frame or test does not host shards.
     */
    fun shardDiagnostics(): List<ShardDiagnostic> = emptyList()

    /**
     * Structured dashboard engine & live Vitro drawing diagnostics, or null when not provided.
     * Exposed in `GET /manage/api/diagnostics` so clients can inspect native views, browser islands,
     * and frontend fallbacks without parsing localized text or logs.
     */
    fun engineDiagnostics(): EngineDiagnostic? = null
}

/**
 * Redacted snapshot of the dashboard engine (and Vitro's live drawing breakdown when active),
 * for the Manage API. Never carries credentials, media, or private entity state.
 */
data class EngineDiagnostic(
    /** Engine display name (e.g. `"Vitro"`, `"GeckoView 159"`). */
    val name: String,
    /** Whether Vitro is enabled in panel settings. */
    val vitroEnabled: Boolean = false,
    /** Whether Vitro is actively drawing the dashboard right now (`drawing != null`). */
    val vitroActive: Boolean = false,
    /** Whether VitroSentinel automatically disabled Vitro after a crash or loop. */
    val sentinelDisabled: Boolean = false,
    /** Live Vitro drawing snapshot when [vitroActive] is true, else null. */
    val drawing: dev.glassworks.engine.Drawing? = null,
)

/**
 * Redacted status and optional structured diagnostics contributed by a shard, for the Manage API.
 * Never carries credentials, media, or private user content.
 */
data class ShardDiagnostic(
    val id: String,
    val name: String,
    val version: String,
    val installed: Boolean = true,
    val enabled: Boolean,
    val running: Boolean,
    val uses: List<String> = emptyList(),
    /** One-line status state (`"ok"`, `"working"`, `"problem"`), or null when unset. */
    val statusState: String? = null,
    /** One-line redacted status text, or null when unset. */
    val statusText: String? = null,
    /** Structured diagnostics snapshot from `ShardContext.diagnostics`, or null when none published. */
    val snapshot: Snapshot? = null,
) {
    data class Snapshot(
        val schemaVersion: Int,
        val state: String,
        val summary: String,
        val fields: Map<String, String> = emptyMap(),
        val updatedAtMs: Long = 0L,
        val truncated: Boolean = false,
    )
}
