/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.HaDashboardClient
import dev.glassworks.engine.vitro.model.DashboardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.ui.VitroView
import dev.glassworks.engine.vitro.ui.fallbackReason
import org.json.JSONObject

/**
 * A dashboard HA's frontend draws because Vitro couldn't, looked at again once someone edits it (HA's `lovelace_updated`,
 * #3454): when Vitro can draw it now, it takes the page back by itself. Its config is read first, with HA's page still up,
 * so a dashboard that is still HA's never leaves the screen.
 *
 * Someone's work in HA's page is never interrupted. HA's editors and dialogs aren't always in the address (Take control
 * saves before it opens the editor, a strategy dashboard's YAML editor never says so), so the page itself has to say that
 * nothing is open ([idle]). A page that doesn't say so keeps the panel.
 *
 * An edit stays to be looked at until Vitro took the page or its config says it's still HA's: not when its config can't be
 * read, or the page moves on meanwhile. So does one HA's page shows because its read failed on the last connection: the client
 * reads that one again, with HA's page still up too (#5149). Main thread.
 */
internal class EditedDashboards(
    /** Where HA's page is now, or null while the native view is in front. */
    private val at: () -> String?,
    /** Whether a URL is one of this Home Assistant's dashboards, and the user isn't there for one of HA's own actions (the pencil). */
    private val mine: (url: String) -> Boolean,
    /** Whether HA lists this strategy panel for the user on the current connection. */
    private val listed: (path: String) -> Boolean,
    /** Reads the config HA has for a dashboard: null when it can't be read, for good when HA has none ([none]). */
    private val fetch: (path: String?, done: (config: DashboardConfig?, none: Boolean) -> Unit) -> Unit,
    /** Has the client read or generate a dashboard whose read had failed, as for the native view: [reread], [failedAgain] or [unread]. */
    private val load: (path: String?) -> Unit,
    /** The client needn't follow what [load] asked for any more. */
    private val release: () -> Unit,
    /** Whether Vitro draws what a URL opens, with that config. */
    private val draws: (url: String, config: DashboardConfig) -> Boolean,
    /** Runs something after that many ms. */
    private val later: (ms: Long, run: () -> Unit) -> Unit,
    /** Asks HA's page to say once nothing is open in it: [idle]. */
    private val whenIdle: () -> Unit,
    /** Edited while the native view is up: the next visit asks Vitro again, whatever it couldn't draw before. */
    private val again: (path: String?) -> Unit,
    private val takeBack: (url: String) -> Unit,
) {
    private val edited = HashSet<String?>()
    /** Those Vitro's own read failed for, on a connection that's gone: Vitro's again once the page can go, whatever they are now. */
    private val failed = HashSet<String?>()
    /** The one of [failed] the client reads ([load]) while HA's page shows it. */
    private var loading: Path? = null
    private var asked = 0
    private var failures = 0
    /** What HA answered for one edited while its page is up. Each of its pages is judged by this, and drawn from it ([newer]). */
    private val newer = HashMap<String?, DashboardConfig>()
    /** The dashboard Vitro can draw now, while HA's page hasn't said it can go. */
    private var drawable: Path? = null

    /** HA saved the dashboard at [path] (null: the default one). */
    fun updated(path: String?) {
        if (path in StrategyPanels.ALL) return // Strategy panels have no Lovelace config to edit.
        newer -= path // read before this edit
        if (at() == null) return again(path)
        failed -= path
        if (loading == Path(path)) stopLoading()
        edited += path
        look()
    }

    /**
     * The connection is back: an edit made while it was down was never heard of. A dashboard Vitro's read had [failed] for goes
     * back to Vitro, whose client reads it again itself, more than once: HA's config for it is not asked for, as Home and HA's
     * panels have none.
     */
    fun reconnected(failed: Boolean) {
        newer.clear()
        drawable = null
        stopLoading()
        val url = at() ?: return
        // With a dialog open over it too: it's looked at once that closes.
        if (mine(url)) {
            val path = LovelaceParser.parseRoute(url).first
            if (failed) this.failed += path
            else if (path !in StrategyPanels.ALL) edited += path
        }
        look()
    }

    /** The native view has the page again, however it came: what HA's page shows next, it shows for a reason of its own. */
    fun nativeIsBack() {
        failed.clear()
        drawable = null
        loading = null // the native view's to follow now
    }

    /** HA's page moved, or is up. */
    fun look() {
        failures = 0
        // Moved on inside HA's page, to another dashboard.
        if (loading != null && at()?.let { Path(LovelaceParser.parseRoute(it).first) != loading } == true) stopLoading()
        read()
    }

    private fun read() {
        val path = here()?.takeIf { it.value in edited || it.value in failed || it.value in newer } ?: return
        val turn = ++asked
        if (path.value in failed && path.value !in newer) {
            when {
                loading != path -> { drawable = null; loading = path; load(path.value) }
                drawable == path -> whenIdle() // [unread]
            }
            return
        }
        drawable = null
        // Another page of a dashboard already read.
        if (path.value !in edited || path.value in failed) return decide(path, newer.getValue(path.value))
        fetch(path.value) { config, none ->
            if (turn != asked || here() != path) return@fetch
            if (none) {
                edited -= path.value
                newer -= path.value
                return@fetch
            }
            if (config == null) {
                // HA is busy or starting: again by itself, a few times, then as the page next moves.
                RETRY_MS.getOrNull(failures++)?.let { ms -> later(ms) { if (turn == asked) read() } }
                return@fetch
            }
            newer[path.value] = config
            decide(path, config)
        }
    }

    private fun decide(path: Path, config: DashboardConfig) {
        if (at()?.let { draws(it, config) } == true) {
            drawable = path
            whenIdle()
        } else {
            edited -= path.value
            failed -= path.value
        }
    }

    /** The client has [config] for the dashboard at [path]: true when it's the one it reads for HA's page ([load]). */
    fun reread(path: String?, config: DashboardConfig): Boolean {
        val mine = Path(path)
        if (loading != mine) return false
        newer[path] = config
        if (here() == mine) decide(mine, config)
        return true
    }

    /** It couldn't be read this time either: true when it's the one read for HA's page, which stays as it is. */
    fun failedAgain(path: String?): Boolean {
        if (loading != Path(path)) return false
        stopLoading()
        drawable = null
        failed -= path
        newer -= path
        return true
    }

    /** HA sends the dashboard at [path] elsewhere, which only the native view follows: it takes the page without a config. */
    fun unread(path: String?) {
        if (loading == null || loading != Path(path)) return
        drawable = loading
        if (here() == loading) whenIdle()
    }

    private fun stopLoading() {
        if (loading == null) return
        loading = null
        release()
    }

    /** HA's page says nothing of the user's is open in it, as asked. */
    fun idle() {
        val path = drawable ?: return
        val url = at()
        if (url == null || here() != path) return
        drawable = null
        edited -= path.value
        failed -= path.value
        loading = null
        takeBack(url)
        newer -= path.value // drawn from it now
    }

    /** HA can replace the address while a retry is waiting, including a move to Energy's setup wizard. */
    fun waitsForIdle(url: String): Boolean {
        val path = LovelaceParser.parseRoute(url).first
        return path in newer || path in failed
    }

    /** The config of the dashboard [url] is of, as edited since Vitro last drew it, or null. HA's page says when it can go ([look]). */
    fun newer(url: String): DashboardConfig? = newer[LovelaceParser.parseRoute(url).first]

    /** Vitro has HA's config for the dashboard at [path] on screen. */
    fun shown(path: String?) {
        newer -= path
    }

    /** Another Home Assistant or sign-in. */
    fun forget() {
        newer.clear()
        edited.clear()
        failed.clear()
        drawable = null
        loading = null
        asked++
    }

    private companion object {
        val RETRY_MS = longArrayOf(2_000L, 10_000L, 60_000L)
    }

    private data class Path(val value: String?)

    /** The dashboard HA's page shows, or null while it's no time to look: not in front, not ours, or something open over it. */
    private fun here(): Path? {
        val url = at()?.takeIf { mine(it) && !FallbackReturn.inFrontendWorkflow(it) } ?: return null
        val path = LovelaceParser.parseRoute(url).first
        // Check both before asking the page and when it answers. The connection can change in between.
        if (path != null && path in StrategyPanels.ALL && !listed(path)) return null
        return Path(path)
    }
}

/** The config HA has now for the dashboard at [path], null when it can't be read, or HA has none. [done] runs on the socket's thread. */
internal fun HaDashboardClient.readConfig(path: String?, done: (config: DashboardConfig?, none: Boolean) -> Unit) {
    val msg = JSONObject().put("type", "lovelace/config").put("force", false)
    if (path != null) msg.put("url_path", path)
    callWs(msg) { ok, result, error ->
        val config = (result as? JSONObject)?.takeIf { ok }?.let { runCatching { LovelaceParser.parseDashboard(it) }.getOrNull() }
        done(config, error?.optString("code") == HaDashboardClient.CONFIG_NOT_FOUND)
    }
}

/** Whether Vitro draws the view that [url] opens for [userId], with its dashboard's [config]. */
internal fun VitroView.drawsWith(url: String, config: DashboardConfig, userId: String?): Boolean {
    if (WebFallback.dashboardReason(config) != null) return false
    val view = config.views.getOrNull(config.viewIndex(LovelaceParser.parseRoute(url).second, userId)) ?: return false
    return fallbackReason(view) == null && !popUpInFrontend(url, view)
}

/** Whether the view of the dashboard on screen that [url] opens for [userId] goes to HA's frontend: a strategy, a card or row Vitro doesn't draw ([WebFallback]), or a Bubble Card pop-up fragment ([FrontendLinks]). */
internal fun VitroView.leavesToFrontend(url: String, userId: String?): Boolean {
    val d = dashboard ?: return false
    val view = d.views.getOrNull(d.viewIndex(LovelaceParser.parseRoute(url).second, userId)) ?: return false
    return fallbackReason(view) != null || popUpInFrontend(url, view)
}

/** Whether [url] opens a Bubble Card pop-up on [view] that Vitro doesn't draw as Bubble does ([dev.glassworks.engine.vitro.ui.PopUpHost]). */
private fun VitroView.popUpInFrontend(url: String, view: ViewConfig): Boolean =
    FrontendLinks.opensPopUp(url, view, IslandScripts.of(resourcesList)) && !popUps.draws(view, url)
