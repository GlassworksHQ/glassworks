/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.settings.settingsText
import dev.glassworks.shard.format.ShardPackage
import dev.glassworks.shard.format.ShardRefusal
import dev.glassworks.shards.CommunityCatalogs
import dev.glassworks.shards.HostedCatalog
import dev.glassworks.shards.ShardHost
import dev.glassworks.shards.ShardLinks
import dev.glassworks.shards.ShardsPage
import dev.glassworks.shards.ShardStore
import dev.glassworks.shards.ShardUpdates
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.MultipartFile
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Installing and updating shards, the Manage page's alone (#940, docs/design/shards/README.md, "Installing, updating,
 * removing"): an upload, a link, or an update a link has. Each goes in two steps. First the package is copied into the
 * panel and verified there ([ShardStore.stage]), and the install screen shows what it is: its publisher and key, what it
 * uses and the trust sentence. Then, when the administrator confirms Install on that screen, the same copy installs.
 *
 * The server lets only a browser signed in with Home Assistant (a live-verified administrator) here. One upload or
 * download at a time; each browser has at most one install waiting, for [PENDING_MS].
 */
class ManageShards(
    private val host: ShardHost,
    private val links: ShardLinks,
    val updates: ShardUpdates,
    /** The free bytes where the shards go. */
    private val freeSpace: () -> Long,
    /** Restarts the app once the answer has gone out: an update of a shard that's on runs only after it. */
    private val restart: () -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    /** Whether a key is one of Glassworks' own ([dev.glassworks.shards.OfficialShards]); a test passes its own. */
    private val official: (dev.glassworks.shard.format.ShardKey) -> Boolean = dev.glassworks.shards.OfficialShards::isOfficial,
    /** Runs alongside [ShardUpdates.check] when Manage opens `/` or `/shards` (e.g., to refresh the hosted catalog). */
    private val onCheck: () -> Unit = {},
    /** Hosted default shard index for community browsing (#941). */
    private val hosted: HostedCatalog? = null,
    /** User-configured custom community catalogs (#941). */
    private val catalogs: CommunityCatalogs? = null,
    /** Hardware availability check for compatibility badges on community shards. */
    private val hasHardware: (String) -> Boolean = { true },
) : ManageExtensions {
    override val uploadPath = UPLOAD
    override val actions = setOf(LINK, UPDATE, INSTALL, CANCEL, CATALOG_REFRESH, CATALOG_ADD, CATALOG_REMOVE)
    override fun checkUpdates() {
        updates.check()
        onCheck()
    }

    override fun content(session: String, viewer: ManagePages.Viewer, query: Map<String, String>, typed: Map<String, String>): ManageExtensions.Content {
        val waiting = waitingFor(session)
        return ManageExtensions.Content(
            lead(viewer.csrf, viewer.homeAssistant, waiting),
            cards(viewer.csrf, viewer.homeAssistant, waiting, null, query, typed),
        )
    }

    /** An install that waits goes on with its browser: what was uploaded needn't be sent again. */
    override fun signedInAgain(was: String, now: String) = synchronized(pending) {
        for (p in pending.values.filter { it.session == was }) pending[p.token] = Pending(p.token, p.staged, now, p.link, p.at)
    }

    override fun post(server: ManageServer, req: HttpRequest, session: Session, viewer: ManagePages.Viewer): HttpResponse =
        server.handleShardAction(req, session, viewer)

    private fun ManageServer.handleShardAction(req: HttpRequest, s: Session, viewer: ManagePages.Viewer): HttpResponse {
        val sh = this@ManageShards
        if (req.path == ManageShards.CANCEL) {
            sh.waiting(req.form["t"], s.id)?.let(sh::cancel)
            return HttpResponse.seeOther(SHARDS)
        }
        checkAdministrator(s)?.let { problem ->
            logShards("${who(s)} couldn't install or update a shard: $problem")
            return if (req.path == ManageShards.UPLOAD) uploadRefused(req, s, problem) else shardsPage(s, viewer, problem, 403)
        }
        return when (req.path) {
            ManageShards.UPLOAD -> staged(s, viewer, sh.upload(req, s.id), Got.UPLOAD) { why -> uploadRefused(req, s, why) }
            ManageShards.LINK -> staged(
                s,
                viewer,
                sh.fromLink(
                    req.form["url"].orEmpty(),
                    s.id,
                    req.form["expected_key"]?.takeIf { it.isNotBlank() },
                    req.form["expected_id"]?.takeIf { it.isNotBlank() },
                ),
                Got.LINK,
            )
            ManageShards.UPDATE -> staged(s, viewer, sh.update(req.form["id"].orEmpty(), s.id), Got.UPDATE)
            ManageShards.INSTALL -> {
                val p = sh.waiting(req.form["t"], s.id) ?: return shardsPage(s, viewer, manageText("manage.shards.expired"), 410)
                shardInstall(s, viewer, sh, p)
            }
            ManageShards.CATALOG_REFRESH -> {
                hosted?.refresh(force = true)
                catalogs?.refresh(force = true)
                logShards("${who(s)} refreshed shard catalogs")
                HttpResponse.seeOther("$SHARDS?done=catalogRefreshed")
            }
            ManageShards.CATALOG_ADD -> {
                val cc = catalogs ?: return HttpResponse.text(404, manageText("manage.error.notFound"))
                val url = req.form["url"].orEmpty().trim()
                when (val r = cc.add(url)) {
                    CommunityCatalogs.AddResult.Added -> {
                        logShards("${who(s)} added custom shard catalog ${CommunityCatalogs.hostOf(url)}")
                        HttpResponse.seeOther("$SHARDS?done=catalogAdded")
                    }
                    is CommunityCatalogs.AddResult.Refused -> {
                        val why = when (r.kind) {
                            CommunityCatalogs.AddResult.Kind.HTTPS -> manageText("manage.shards.https")
                            CommunityCatalogs.AddResult.Kind.DUPLICATE -> manageText("manage.shards.catalog.duplicate")
                            CommunityCatalogs.AddResult.Kind.LIMIT -> manageText("manage.shards.catalog.limit", "max" to CommunityCatalogs.MAX_SOURCES)
                            CommunityCatalogs.AddResult.Kind.BUSY -> manageText("manage.shards.catalog.busy")
                            CommunityCatalogs.AddResult.Kind.FETCH -> manageText("manage.shards.catalog.fetch")
                            CommunityCatalogs.AddResult.Kind.INVALID -> manageText("manage.shards.catalog.invalid")
                        }
                        shardsPage(s, viewer, why, 422)
                    }
                }
            }
            ManageShards.CATALOG_REMOVE -> {
                val cc = catalogs ?: return HttpResponse.text(404, manageText("manage.error.notFound"))
                val keyOrUrl = req.form["id"]?.takeIf { it.isNotBlank() } ?: req.form["url"].orEmpty()
                val removed = cc.removeByIdOrUrl(keyOrUrl)
                if (removed != null) {
                    logShards("${who(s)} removed custom shard catalog $removed")
                    HttpResponse.seeOther("$SHARDS?done=catalogRemoved")
                } else {
                    HttpResponse.seeOther(SHARDS)
                }
            }
            else -> HttpResponse.text(404, manageText("manage.error.notFound"))
        }
    }

    /** The install screen's Install: installs the staged package verified for this administrator. */
    private fun ManageServer.shardInstall(s: Session, viewer: ManagePages.Viewer, sh: ManageShards, p: ManageShards.Pending): HttpResponse {
        val m = p.staged.manifest
        val update = p.staged.current != null
        val problem = sh.install(p)
        if (problem != null) {
            logShards("${who(s)} couldn't install shard ${m.id} ${m.version}: $problem")
            return shardsPage(s, viewer, problem, 422)
        }
        logShards("${who(s)} ${if (update) "updated" else "installed"} shard ${m.id} ${m.version}, key ${p.staged.publisher.fingerprint}")
        return HttpResponse.seeOther("$SHARDS?done=${if (update) "updated" else "installed"}")
    }

    /** How a package came to the install screen, for the Log. */
    private enum class Got { UPLOAD, LINK, UPDATE }

    private fun ManageServer.staged(s: Session, viewer: ManagePages.Viewer, r: ManageShards.Result, got: Got,
                                         refused: (String) -> HttpResponse = { shardsPage(s, viewer, it, 422) }): HttpResponse = when (r) {
        is ManageShards.Result.Staged -> {
            val m = r.pending.staged.manifest
            logShards("${who(s)} got shard ${m.id} ${m.version} from its ${got.name.lowercase()}, key ${r.pending.staged.publisher.fingerprint}: waiting on the install screen")
            HttpResponse.seeOther(SHARDS)
        }
        is ManageShards.Result.Refused -> {
            logShards("${who(s)} couldn't get a shard to install: ${r.why}")
            refused(r.why)
        }
    }

    /** A package verified and waiting for its install screen's answer, for one browser ([session]). */
    class Pending(val token: String, val staged: ShardStore.Staged, val session: String, val link: String?, val at: Long)

    /** What an upload, a link or an update did: a package waiting at [Staged], or why not. */
    sealed interface Result {
        class Staged(val pending: Pending) : Result
        class Refused(val why: String) : Result
    }

    private val pending = HashMap<String, Pending>()
    private val busy = AtomicBoolean(false)
    private val random = SecureRandom()

    /**
     * An upload's body ([HttpRequest.bodyStream]), a `multipart/form-data` form with the package as its one field:
     * refused before a byte is read when it's too large, the panel lacks the space, or another is going on; then
     * copied in and verified. Nothing of it stays when it fails.
     */
    fun upload(req: HttpRequest, session: String): Result {
        val boundary = MultipartFile.boundary(req.headers["content-type"]) ?: return Result.Refused(manageText("manage.shards.notPackage"))
        if (req.bodyLength > ShardPackage.MAX_ZIP + FORM_OVERHEAD) return Result.Refused(manageText("manage.shards.tooLarge"))
        if (freeSpace() < req.bodyLength + SPACE_MARGIN) return Result.Refused(manageText("manage.shards.space"))
        val body = req.bodyStream ?: return Result.Refused(manageText("manage.shards.cut"))
        return oneAtATime {
            try {
                stage(MultipartFile.open(body, boundary, FIELD), session, link = null)
            } catch (e: ShardRefusal) {
                Result.Refused(refusal(e))
            } catch (e: ShardStore.RemovalPending) {
                Result.Refused(manageText("manage.shards.restartFirst"))
            } catch (e: IOException) {
                Result.Refused(manageText("manage.shards.cut"))
            }
        }
    }

    /** A link pasted on the page or picked from the community catalog: HTTPS only, fetched and verified as an upload is. */
    fun fromLink(raw: String, session: String, expectedKey: String? = null, expectedId: String? = null): Result {
        val link = ShardLinks.checked(raw) ?: return Result.Refused(manageText("manage.shards.https"))
        return fetch(link, session, expectedKey, expectedId)
    }

    /** The update shard [id]'s link has: fetched again, and shown on the install screen like a new install. */
    fun update(id: String, session: String): Result {
        val link = host.store.link(id) ?: return Result.Refused(settingsText("settings.shards.gone"))
        return fetch(link, session)
    }

    private fun fetch(link: String, session: String, expectedKey: String? = null, expectedId: String? = null): Result {
        if (freeSpace() < ShardPackage.MAX_ZIP + SPACE_MARGIN) return Result.Refused(manageText("manage.shards.space"))
        return oneAtATime {
            try {
                links.fetch(link, null, null).use { f ->
                    val body = f.body ?: throw IOException("nothing to fetch")
                    stage(body, session, link, expectedKey, expectedId)
                }
            } catch (e: ShardRefusal) {
                Result.Refused(refusal(e))
            } catch (e: ShardStore.RemovalPending) {
                Result.Refused(manageText("manage.shards.restartFirst"))
            } catch (e: IOException) {
                Result.Refused(manageText("manage.shards.fetch"))
            }
        }
    }

    private inline fun oneAtATime(f: () -> Result): Result {
        if (!busy.compareAndSet(false, true)) return Result.Refused(manageText("manage.shards.busy"))
        try {
            return f()
        } finally {
            busy.set(false)
        }
    }

    /** Stages [body] and keeps it for [session], in place of what that browser had waiting. */
    private fun stage(
        body: java.io.InputStream,
        session: String,
        link: String?,
        expectedKey: String? = null,
        expectedId: String? = null,
    ): Result {
        val staged = host.store.stage(body)
        if (expectedKey != null && staged.publisher.fingerprint != expectedKey) {
            host.store.discard(staged)
            return Result.Refused(manageText("manage.shards.market.keyMismatch"))
        }
        if (expectedId != null && staged.manifest.id != expectedId) {
            host.store.discard(staged)
            return Result.Refused(manageText("manage.shards.market.idMismatch"))
        }
        val p = Pending(token(), staged, session, link, now())
        synchronized(pending) {
            expire()
            pending.values.filter { it.session == session }.forEach { drop(it) }
            pending[p.token] = p
        }
        return Result.Staged(p)
    }

    /** [session]'s install waiting under [token], or null when there's none (any more). */
    fun waiting(token: String?, session: String): Pending? = synchronized(pending) {
        expire()
        pending[token]?.takeIf { it.session == session }
    }

    /** [session]'s install waiting, whichever it is. */
    fun waitingFor(session: String): Pending? = synchronized(pending) {
        expire()
        pending.values.firstOrNull { it.session == session }
    }

    /** Drops [p] without installing it. */
    fun cancel(p: Pending) = synchronized(pending) { drop(p) }

    /**
     * Installs [p], once the administrator confirmed on the install screen: from the copy it showed. Returns null when
     * it installed, else why not. An update of a shard that's on restarts the app.
     */
    fun install(p: Pending): String? {
        synchronized(pending) { if (pending.remove(p.token) == null) return manageText("manage.shards.expired") }
        val need = p.staged.pkg.files.sumOf { it.size }
        if (freeSpace() < need + SPACE_MARGIN) {
            host.store.discard(p.staged)
            return manageText("manage.shards.space")
        }
        val wasOn = p.staged.manifest.id in host.store.enabledIds()
        return try {
            host.store.install(p.staged, p.link)
            if (wasOn) restart()
            null
        } catch (e: ShardRefusal) {
            refusal(e)
        } catch (e: ShardStore.RemovalPending) {
            manageText("manage.shards.restartFirst")
        } catch (e: IOException) {
            manageText("manage.shards.failed")
        }
    }

    // ------------------------------------------------------------------ the page

    /**
     * The Shards page's cards after the shared list: the install screen while [waiting] is, else the shards with a
     * newer version on their link, then Install a shard. [homeAssistant]: the browser signed in with Home Assistant;
     * one signed in with the code alone is told who can install. The markup is [HTML]'s; every word, the catalogs'.
     */
    fun cards(csrf: String, homeAssistant: Boolean, waiting: Pending?, problem: String?, query: Map<String, String> = emptyMap(), typed: Map<String, String> = emptyMap()): String {
        val err = problem?.let { HTML.fill("error", "text" to it) }.orEmpty()
        // While an install waits, its screen is the page's first card ([lead]) and nothing else is offered.
        if (waiting != null && homeAssistant) return err
        val rows = host.store.ids().mapNotNull { id ->
            val v = updates.available(id) ?: return@mapNotNull null
            val name = host.store.installed(id)?.manifest?.name ?: return@mapNotNull null
            HTML.fill("update", "name" to name, "available" to manageText("manage.shards.available", "version" to v),
                "button_html" to if (homeAssistant) button(UPDATE, csrf, mapOf("id" to id), manageText("manage.shards.update"), primary = true) else "")
        }
        val updateCard = if (rows.isEmpty()) "" else HTML.fill("updates", "title" to manageText("manage.shards.updates"), "rows_html" to rows.joinToString(""))
        val marketplace = ManageMarketplace.cards(host, hosted, catalogs, hasHardware, csrf, homeAssistant, query, typed[ManageExtensions.CATALOG].orEmpty(), ::button)
        val forms = if (!homeAssistant) HTML.fill("admin", "text" to manageText("manage.action.admin"))
        else HTML.fill("forms",
            "upload" to "$UPLOAD?csrf=$csrf", "file" to manageText("manage.shards.file"), "field" to FIELD, "uploadLabel" to manageText("manage.shards.upload"),
            "linkAction" to LINK, "csrf" to csrf, "link" to manageText("manage.shards.link"), "typed" to typed[ManageExtensions.LINK].orEmpty(), "max" to ShardLinks.MAX_LINK.toString(),
            "fetch" to manageText("manage.shards.fetchIt"))
        return err + updateCard + marketplace + HTML.fill("install", "title" to manageText("manage.shards.install"), "trust" to ShardsPage.TRUST, "forms_html" to forms) +
            HTML.fill("style")
    }

    /** The install screen above the list while [waiting] is, for an administrator; else nothing. */
    fun lead(csrf: String, homeAssistant: Boolean, waiting: Pending?): String =
        if (waiting != null && homeAssistant) screen(csrf, waiting) + HTML.fill("style") else ""

    /** The install screen: what the package is, who signed it, what it uses, and the one sentence. */
    private fun screen(csrf: String, p: Pending): String {
        val m = p.staged.manifest
        val current = p.staged.current
        val title = if (current == null) manageText("manage.shards.installTitle", "name" to m.name)
            else manageText("manage.shards.updateTitle", "name" to m.name, "version" to m.version)
        val facts = listOfNotNull(
            manageText("manage.shards.version") to (if (current == null) m.version else manageText("manage.shards.replaces", "version" to m.version, "current" to current.manifest.version)),
            settingsText("settings.shards.publisher") to ShardsPage.publisherLine(m.publisher, p.staged.publisher, upload = true, official = official),
            settingsText("settings.shards.uses") to ShardsPage.uses(m.uses),
            p.staged.newUses.takeIf { current != null && it.isNotEmpty() }?.let { manageText("manage.shards.newUses") to ShardsPage.uses(it) },
        ).joinToString("") { (k, v) -> HTML.fill("fact", "label" to k, "value" to v) }
        val after = when {
            current == null -> manageText("manage.shards.installsOff")
            current.enabled -> manageText("manage.shards.restarts")
            else -> manageText("manage.shards.staysOff")
        }
        val label = if (current == null) manageText("manage.shards.installIt") else manageText("manage.shards.update")
        val buttons = button(CANCEL, csrf, mapOf("t" to p.token), manageText("manage.cancel"), primary = false) +
            button(INSTALL, csrf, mapOf("t" to p.token), label, primary = true)
        return HTML.fill("screen", "title" to title, "facts_html" to facts, "trust" to ShardsPage.TRUST, "after" to after, "buttons_html" to buttons)
    }

    private fun button(action: String, csrf: String, fields: Map<String, String>, label: String, primary: Boolean): String =
        HTML.fill("button", "action" to action, "csrf" to csrf, "label" to label, "primary" to if (primary) " primary" else "",
            "fields_html" to fields.entries.joinToString("") { (k, v) -> HTML.fill("field", "name" to k, "value" to v) })

    private fun expire() {
        pending.values.filter { now() - it.at > PENDING_MS }.forEach { drop(it) }
    }

    private fun drop(p: Pending) {
        pending.remove(p.token)
        host.store.discard(p.staged)
    }

    private fun token(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    companion object {
        private const val SHARDS = "/shards"
        const val UPLOAD = "/shards/upload"
        const val LINK = "/shards/link"
        const val INSTALL = "/shards/install"
        const val CANCEL = "/shards/cancel"
        const val UPDATE = "/shards/update"
        const val CATALOG_REFRESH = "/shards/catalog/refresh"
        const val CATALOG_ADD = "/shards/catalog/add"
        const val CATALOG_REMOVE = "/shards/catalog/remove"

        /** The form's file field. */
        const val FIELD = "package"

        /** How long an install screen waits for its answer. */
        const val PENDING_MS = 10 * 60 * 1000L

        /** A form's own bytes around the file: its boundary lines and part headers. */
        private const val FORM_OVERHEAD = 64 * 1024L

        /** Free space kept beyond what a package needs, so the panel never fills its storage. */
        private const val SPACE_MARGIN = 64L * 1024 * 1024

        /** Why a package can't install, in words, by its kind ([ShardRefusal.Kind]). */
        fun refusal(e: ShardRefusal): String = when (e.kind) {
            ShardRefusal.Kind.TOO_LARGE -> manageText("manage.shards.tooLarge")
            ShardRefusal.Kind.SIGNATURE -> manageText("manage.shards.signature")
            ShardRefusal.Kind.WRONG_KEY -> manageText("manage.shards.wrongKey")
            ShardRefusal.Kind.ABI -> manageText("manage.shards.abi")
            ShardRefusal.Kind.API_VERSION -> manageText("manage.shards.newerApp")
            ShardRefusal.Kind.ANDROID_VERSION -> manageText("manage.shards.newerAndroid")
            ShardRefusal.Kind.NOT_NEWER -> manageText("manage.shards.notNewer")
            else -> manageText("manage.shards.notPackage")
        }

        /** The page's markup, by fragment ([Fragments]). */
        private val HTML = Fragments("/dev/glassworks/manage/shards.html")
    }
}
