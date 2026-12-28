/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.PaneState
import dev.glassworks.pane.SettingsItem
import dev.glassworks.pane.copyKey
import dev.glassworks.settings.ShardCatalogRows
import dev.glassworks.web.HttpRequest
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * What All panels asks of one panel beyond its settings: how it's doing, a picture of its screen, to show which one it is,
 * its settings as a backup file, and safe operational actions (reloading, restarting, updating, rebooting, and opening or
 * closing network setup). [ManageApi] checks the sign-in first, with this panel's own Home Assistant: administrators only.
 *
 * Destructive or credential-bearing actions (factory reset, untrusted shard installs, Network ADB, Wi-Fi credentials) stay
 * Manage-UI-only and off this API.
 */
class ManageFleet(
    private val host: ManageHost,
    /** The Log. */
    private val log: (String) -> Unit,
    /** One change, as the settings pages make it: null, why not, or [pending] while it still runs. */
    private val apply: (SettingsItem, String) -> String? = { _, _ -> null },
    private val pending: String = "",
    private val now: () -> Long = System::currentTimeMillis,
    private val pictureMs: Long = PanelScreen.WAIT_MS,
    private val monoMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    /** An answer: JSON, or bytes of [type]. */
    class Answer(val status: Int, val json: JSONObject? = null, val bytes: ByteArray? = null, val type: String = "", val headers: Map<String, String> = emptyMap())

    /**
     * The picture being drawn, and since when; one at a time. A second browser, or a page asked twice, gets
     * "busy" rather than a queue on a slow panel, also after the first one gave up waiting: the panel is still at it.
     */
    private class Drawing(val sinceMs: Long)

    private val drawing = AtomicReference<Drawing?>()

    private fun startDrawing(): Drawing? {
        val now = Drawing(monoMs())
        val before = drawing.get()
        // One that never ended (the app's window went meanwhile) doesn't hold the next one off for good.
        if (before != null && now.sinceMs - before.sinceMs < LOST_MS) return null
        return now.takeIf { drawing.compareAndSet(before, it) }
    }

    fun takes(path: String) = path in PATHS

    /** The [ManageScope] required to call [req] on this fleet handler. */
    fun requiredScope(req: HttpRequest, fields: Map<String, String> = req.form): ManageScope = when (req.path) {
        HEALTH, BACKUP -> ManageScope.DIAGNOSTICS
        SCREEN -> ManageScope.SCREEN
        IDENTIFY -> ManageScope.ACTIONS
        SHARDS -> ManageScope.SOFTWARE
        ACTION -> when (fields["action"]) {
            OverviewAction.UPDATE.key, INSTALL, INSTALL_FRAME -> ManageScope.SOFTWARE
            else -> ManageScope.ACTIONS
        }
        else -> ManageScope.DIAGNOSTICS
    }

    /** Operations exposed on `/manage/api/action` for live HA administrators only (never delegated to scoped clients). */
    fun requiresHaAdmin(req: HttpRequest, fields: Map<String, String> = req.form): Boolean =
        req.path == ACTION && fields["action"] in HA_ADMIN_ACTIONS

    fun handle(req: HttpRequest, who: String, fields: Map<String, String> = req.form, redactForClient: Boolean = false): Answer = when {
        req.path == HEALTH && req.method == "GET" -> Answer(200, health(host.status(), redactForClient))
        req.path == BACKUP && req.method == "GET" -> backup(who)
        req.path == SCREEN && req.method == "POST" -> picture(if (fields["size"] == "full") PanelScreen.FULL else PanelScreen.SMALL, who)
        req.path == IDENTIFY && req.method == "POST" -> identify(fields["name"].orEmpty(), who)
        req.path == ACTION && req.method == "POST" -> action(fields["action"].orEmpty(), who)
        req.path == SHARDS && req.method == "POST" -> shard(fields["id"].orEmpty(), fields["offer"].orEmpty(), fields["uses"].orEmpty(), who)
        else -> problem(405, manageText("manage.error.notAllowed"), "method_not_allowed")
    }

    // ------------------------------------------------------------------ how it's doing

    private fun health(s: PanelStatus, redactForClient: Boolean): JSONObject {
        fun tone(t: Tile.Tone?) = when (t) {
            Tile.Tone.OK -> "ok"
            Tile.Tone.WORKING -> "work"
            Tile.Tone.PROBLEM -> "bad"
            Tile.Tone.OFF, null -> "off"
        }
        fun safe(text: String) = if (redactForClient) Redact.text(text, keepAdbKeys = false) else text
        val o = JSONObject().put("api", ManageApi.VERSION).put("frame", s.frame).put("version", s.version).put("up", ManagePages.duration(s.uptimeMs))
            .put("aspect", (s.aspect * 1000).roundToInt() / 1000.0)
        normalizedCommit(s.gitCommit)?.let { o.put("git_commit", it) }
        s.display?.let { o.put("display", displayJson(it)) }
        o.put(
            "tiles",
            JSONArray(
                s.tiles.map {
                    val value = if (redactForClient) safe(it.inFile ?: it.value) else it.value
                    val detail = safe(it.note ?: it.detail)
                    JSONObject().put("label", it.label).put("value", value).put("detail", detail).put("tone", tone(it.tone))
                },
            ),
        )
        o.put("panes", JSONArray(s.panes.filter { it.state.kind == PaneState.Kind.PROBLEM }.map { JSONObject().put("id", it.id).put("title", it.title).put("detail", safe(it.state.detail)) }))
        o.put("screen", host.screen != null).put("backup", true)
        host.update()?.let { u -> o.put("update", JSONObject().put("version", u.version ?: "").put("installing", u.installing).put("tap", u.tap)) }
        host.frameUpdate()?.let { u -> o.put("frameUpdate", JSONObject().put("version", u.version ?: "").put("installing", u.installing)) }
        o.put("shards", JSONArray(offered(s).map(::shard)))
        return o.put("actions", JSONArray(ACTIONS.filter { actionAvailable(it) && (!redactForClient || it !in HA_ADMIN_ACTIONS) }))
    }

    private fun actionAvailable(name: String): Boolean = when (name) {
        INSTALL -> host.actions.canInstallUpdate
        INSTALL_FRAME -> host.actions.canInstallFrameUpdate
        REBOOT -> host.actions.canReboot
        OPEN_SETUP, CLOSE_SETUP -> host.actions.canControlSetup
        else -> true
    }

    // ------------------------------------------------------------------ the screen

    /** A picture for [who], or why there is none. Also what the panel's own Manage page shows ([ManageRemote]). [awake]: only of a
     * screen that's on, not what a dark one would show. */
    fun picture(maxSide: Int, who: String?, awake: Boolean = false): Answer {
        val screen = host.screen ?: return problem(409, manageText("manage.screen.none"), "screen_unavailable")
        val mine = startDrawing() ?: return problem(503, manageText("manage.screen.busy"), "screen_busy", mapOf("Retry-After" to "1"))
        val shot = AtomicReference<PanelScreen.Shot>()
        val drawn = CountDownLatch(1)
        screen.picture(maxSide) {
            shot.compareAndSet(null, it)
            drawing.compareAndSet(mine, null)
            drawn.countDown()
        }
        drawn.await(pictureMs, TimeUnit.MILLISECONDS)
        return when (val s = shot.get()) {
            is PanelScreen.Shot.Picture -> if (awake && s.asleep) problem(409, manageText("manage.screen.dark"), "screen_dark") else {
                who?.let { log("$it looked at the panel's screen") }
                Answer(200, bytes = s.jpeg, type = "image/jpeg", headers = mapOf(ASLEEP to if (s.asleep) "1" else "0"))
            }
            PanelScreen.Shot.Private -> problem(409, manageText("manage.screen.private"), "screen_private")
            PanelScreen.Shot.Nothing -> problem(409, manageText("manage.screen.nothing"), "screen_empty")
            null -> problem(503, manageText("manage.screen.slow"), "screen_timeout")
        }
    }

    private fun identify(name: String, who: String): Answer {
        val screen = host.screen ?: return problem(409, manageText("manage.screen.none"), "screen_unavailable")
        // Drawn as text on the panel: one line, no control characters, never longer than it can show.
        val shown = name.filter { !it.isISOControl() }.trim().take(PanelScreen.MAX_NAME).ifEmpty { host.name }
        val why = screen.identify(shown)
        log(if (why == null) "$who had the panel show which one it is" else "$who asked the panel to show which one it is: $why")
        return if (why == null) Answer(200, JSONObject().put("ok", true)) else problem(409, why, "action_unavailable")
    }

    // ------------------------------------------------------------------ its settings as a file, and its actions

    private fun backup(who: String): Answer {
        log("$who downloaded a backup of the settings")
        return Answer(200, SettingsBackup.of(host.status(), now()).json())
    }

    private fun action(name: String, who: String): Answer {
        val run: (PanelActions) -> String? = OverviewAction.entries.firstOrNull { it.key == name }?.run ?: when (name) {
            INSTALL -> PanelActions::installUpdate
            INSTALL_FRAME -> PanelActions::installFrameUpdate
            REBOOT -> PanelActions::reboot
            OPEN_SETUP -> PanelActions::openSetup.takeIf { host.actions.canControlSetup }
            CLOSE_SETUP -> PanelActions::closeSetup.takeIf { host.actions.canControlSetup }
            else -> null
        } ?: return problem(404, manageText("manage.error.notFound"), "action_not_found")
        return when (val why = run(host.actions)) {
            null -> { log("$who ran $name"); Answer(200, JSONObject().put("ok", true).put("action", name)) }
            pending -> { log("$who ran $name (still starting)"); Answer(202, JSONObject().put("pending", true).put("action", name)) }
            else -> { log("$who couldn't run $name: $why"); problem(409, why, "action_unavailable") }
        }
    }

    // ------------------------------------------------------------------ official shards

    /** The official shards this panel's Shards page lists ("Add a shard"); none where it takes no packages. */
    internal fun offered(s: PanelStatus): List<ShardCatalogRows.Card> =
        if (refusesShardPost("/$SHARDS_PAGE")) emptyList()
        else (s.sections.firstOrNull { it.id == SHARDS_PAGE }?.items as? ShardCatalogRows)?.cards.orEmpty()

    /** What [card]'s button does now: install it, or update it; null when there's nothing to do, or it can't run here. */
    internal fun offer(card: ShardCatalogRows.Card) = (card.state as? SettingsItem.Action)?.takeIf { it.copyKey in OFFERS }

    private fun shard(card: ShardCatalogRows.Card): JSONObject {
        val offer = offer(card)
        return JSONObject().put("id", card.id).put("name", card.name).put("about", card.description.text()).put("uses", card.usesLine)
            .put("status", card.status().orEmpty()).put("working", card.working())
            .put("can", offer?.copyKey.orEmpty()).put("offer", offer?.title.orEmpty()).put("ask", offer?.confirm?.detail.orEmpty())
    }

    /**
     * Installs or updates the official shard [id], as its button on the Shards page does: only a catalog entry, which the
     * panel fetches itself and checks against the catalog's SHA-256 and Glassworks' key. An upload or a link can't come
     * this way. [title] is the offer the person saw, with its version, and [uses] what it said the shard uses:
     * another one now is asked about again.
     */
    private fun shard(id: String, title: String, uses: String, who: String): Answer {
        val card = offered(host.status()).firstOrNull { it.id == id }
        val offer = card?.let(::offer) ?: return problem(409, manageText("manage.shards.notOffered"), "shard_not_offered")
        if (offer.title != title || card.usesLine != uses) return problem(409, manageText("manage.shards.changed"), "shard_offer_changed")
        return when (val why = apply(offer, SettingsItem.Action.RUN)) {
            null -> { log("$who: $title"); Answer(200, JSONObject().put("ok", true).put("status", "applied")) }
            pending -> { log("$who: $title (still going)"); Answer(202, JSONObject().put("pending", true).put("status", "pending")) }
            else -> { log("$who: $title failed: $why"); problem(409, why, "apply_failed") }
        }
    }

    private fun problem(status: Int, why: String, code: String? = null, headers: Map<String, String> = emptyMap()) =
        Answer(status, JSONObject().put("problem", why).also { if (code != null) it.put("code", code) }, headers = headers)

    companion object {
        const val HEALTH = "/manage/api/health"
        const val SCREEN = "/manage/api/screen"
        const val IDENTIFY = "/manage/api/identify"
        const val ACTION = "/manage/api/action"
        const val BACKUP = "/manage/api/backup"
        const val SHARDS = "${ManageApi.PREFIX}$SHARDS_PAGE"
        private val PATHS = setOf(HEALTH, SCREEN, IDENTIFY, ACTION, BACKUP, SHARDS)
        private val COMMIT_HEX = Regex("^[0-9a-f]{7,40}$")

        internal fun normalizedCommit(raw: String?): String? =
            raw?.trim()?.lowercase()?.takeIf { COMMIT_HEX.matches(it) }

        internal fun displayJson(d: PanelDisplay): JSONObject = JSONObject()
            .put("width", d.widthPx)
            .put("height", d.heightPx)
            .put("density", (d.density * 1000).roundToInt() / 1000.0)
            .put("dpi", d.densityDpi)

        /** The Shards page's own copy keys for an official shard's button. */
        private val OFFERS = setOf("install", "update")

        /** Says that the screen is dark now: the picture is what it shows once it wakes. */
        const val ASLEEP = "X-Glassworks-Asleep"

        /** Operational actions beyond [OverviewAction]: app/frame updates, reboot, and network setup control. */
        const val INSTALL = "install"
        const val INSTALL_FRAME = "install-frame"
        const val REBOOT = "reboot"
        const val OPEN_SETUP = "open-setup"
        const val CLOSE_SETUP = "close-setup"
        private val ACTIONS = OverviewAction.entries.map { it.key } + listOf(INSTALL, INSTALL_FRAME, REBOOT, OPEN_SETUP, CLOSE_SETUP)
        private val HA_ADMIN_ACTIONS = setOf(OPEN_SETUP, CLOSE_SETUP)

        /** Sentinel returned while an asynchronous action is still starting (answers `202 {"pending": true}`). */
        const val PENDING = "\u0000pending"

        private const val LOST_MS = 60_000L
    }
}
