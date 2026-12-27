/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.MultipartFile
import dev.glassworks.web.PageShell
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The Manage page's Backup: the panel's settings as a file ([SettingsBackup]) to download, and a file to restore.
 *
 * A restore goes in steps. The upload is read and kept in memory for the browser that sent it, and the page shows what
 * would change, read from the panel each time. Then the picked changes are made, each as the settings pages make one
 * ([apply]); one that asks first on the panel needs its question's answer ([ask], [answered]). The file stays until the
 * person is done with it: a pane it turned on has its settings to restore only after that.
 *
 * The server checks the session and the form's token first; anyone who may change settings here may restore them.
 */
class ManageBackup(
    private val host: ManageHost,
    private val pages: ManagePages,
    /** The Log. */
    private val log: (String) -> Unit,
    /** One change, as the settings pages make it: null, why not, or [pending] while it still runs. */
    private val apply: (SettingsItem, String) -> String?,
    private val pending: String,
    private val ask: (session: String, section: String, key: String, value: String) -> String,
    private val answered: (token: String?, session: String, section: String, key: String, value: String) -> Boolean,
    private val monoMs: () -> Long,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** A file a browser is restoring. [token] changes with each restore, so a form sent twice restores once. */
    private class Waiting(val backup: SettingsBackup, @Volatile var token: String, @Volatile var at: Long, @Volatile var result: Result? = null)

    /** What the last restore did: how many it changed, what it couldn't (label to why), and whether some wait for a restart. */
    private class Result(val done: Int, val problems: List<Pair<String, String>>, val restart: Boolean)

    private val waiting = HashMap<String, Waiting>()
    private val random = SecureRandom()

    /** The session ended: its file goes with it. */
    fun forget(session: String) { synchronized(waiting) { waiting.remove(session) } }

    private fun waitingFor(session: String): Waiting? = synchronized(waiting) {
        waiting.values.removeAll { monoMs() - it.at > KEEP_MS }
        waiting[session]
    }

    // ------------------------------------------------------------------ requests

    fun download(who: String): HttpResponse {
        val at = now()
        val backup = SettingsBackup.of(host.status(), at)
        log("$who downloaded a backup of the settings")
        val slug = backup.name.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifEmpty { "panel" }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ENGLISH).format(Date(at))
        return HttpResponse(200, mapOf(
            "content-type" to "application/json", "cache-control" to "no-store",
            "content-disposition" to "attachment;filename=" + listOf(slug, "backup", stamp).joinToString("-") + ".json",
        ) + PageShell.securityHeaders(), backup.write().toByteArray(Charsets.UTF_8))
    }

    /** The upload, its body not yet read ([HttpRequest.bodyStream]): kept for [session], or why not on the page. */
    fun upload(req: HttpRequest, session: String, viewer: ManagePages.Viewer): HttpResponse {
        fun refused(why: String) = html(422, page(host.status(), viewer, session, why))
        val bytes = try { file(req) } catch (_: IOException) { return refused(manageText("manage.backup.cut")) }
        if (bytes == null || bytes.size > SettingsBackup.MAX_BYTES) return refused(manageText("manage.backup.notOne"))
        return when (val r = SettingsBackup.read(bytes.toString(Charsets.UTF_8))) {
            SettingsBackup.Read.NotOne -> refused(manageText("manage.backup.notOne"))
            SettingsBackup.Read.Newer -> refused(manageText("manage.backup.newer"))
            is SettingsBackup.Read.Ok -> {
                synchronized(waiting) {
                    waiting.remove(session)
                    // Browsers can't pile files up: the oldest goes first.
                    while (waiting.size >= MAX_WAITING) waiting.remove(waiting.minByOrNull { it.value.at }!!.key)
                    waiting[session] = Waiting(r.backup, token(), monoMs())
                }
                HttpResponse.seeOther(PATH)
            }
        }
    }

    /** The form's one file, no more than a byte past the most a backup holds; null when the form isn't one. */
    private fun file(req: HttpRequest): ByteArray? {
        val body = req.bodyStream ?: return null
        val boundary = MultipartFile.boundary(req.headers["content-type"]) ?: return null
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        if (req.bodyLength <= MAX_DRAIN) {
            val file = MultipartFile.open(body, boundary, FIELD)
            while (true) {
                val n = file.read(buf)
                if (n < 0) break
                out.write(buf, 0, minOf(n, SettingsBackup.MAX_BYTES + 1 - out.size()))
            }
            // To the end, also of a file too large: closing on unread bytes resets the connection before the answer shows.
            while (body.read(buf) >= 0) { /* dropped */ }
            return out.toByteArray()
        }
        return null
    }

    fun cancel(session: String): HttpResponse { forget(session); return HttpResponse.seeOther(PATH) }

    // Each brightness limit clamps against the other. Widen the range first when restoring both,
    // even if a file lists the maximum first. Leave single selections and other settings alone.
    private fun restoreOrder(rows: List<SettingsBackup.Row>): List<SettingsBackup.Row> {
        fun limit(key: String) = rows.indexOfFirst {
            it.entry.section == "screen" && it.entry.key == key && it.item is SettingsItem.Slider
        }
        val min = limit("min_manual_brightness")
        val max = limit("max_manual_brightness")
        if (min < 0 || max < 0) return rows
        val currentMax = (rows[max].item as SettingsItem.Slider).value()
        val maxFirst = rows[min].entry.value.toFloat() >= currentMax
        if (maxFirst == (max < min)) return rows
        return rows.toMutableList().also { java.util.Collections.swap(it, min, max) }
    }

    /** Makes the changes the form picked (`r<id>`), keeping a pane's on/off before its settings. */
    fun restore(req: HttpRequest, session: String, who: String): HttpResponse {
        val w = waitingFor(session) ?: return HttpResponse.seeOther("$PATH?done=$GONE")
        synchronized(w) {
            // The same form again (a double click): the page shows what the first one did.
            if (req.form["t"] != w.token) return HttpResponse.seeOther(PATH)
            var done = 0
            var restart = false
            val problems = ArrayList<Pair<String, String>>()
            val picked = w.backup.plan(host.status()).rows.filter { req.form["r${it.id}"] == "1" }
            for (row in restoreOrder(picked)) {
                val item = row.item ?: continue
                val e = row.entry
                if (row.ask != null && !answered(req.form["a${row.id}"], session, e.section, e.key, e.value)) {
                    problems += row.label to manageText("manage.backup.askAgain")
                    continue
                }
                when (val why = apply(item, e.value)) {
                    null -> { done++; restart = restart || SettingsChange.restarts(item); log("$who changed ${row.label} from a backup") }
                    pending -> { problems += row.label to manageText("manage.panels.pending"); log("$who changed ${row.label} from a backup (still applying)") }
                    else -> { problems += row.label to why; log("$who couldn't change ${row.label} from a backup: $why") }
                }
            }
            w.result = Result(done, problems, restart || w.result?.restart == true)
            w.at = monoMs()
            w.token = token()
        }
        return HttpResponse.seeOther(PATH)
    }

    // ------------------------------------------------------------------ the page

    fun page(req: HttpRequest, session: String, viewer: ManagePages.Viewer): HttpResponse =
        html(200, page(host.status(), viewer, session, if (req.query["done"] == GONE) manageText("manage.backup.expired") else null))

    private fun page(status: PanelStatus, viewer: ManagePages.Viewer, session: String, problem: String?): String {
        val w = waitingFor(session)
        val err = problem?.let { HTML.fill("error", "text" to it) }.orEmpty()
        val cards = if (w != null) result(w, viewer) + review(w, status, session, viewer) else HTML.fill(
            "start",
            "save" to manageText("manage.backup.save"), "file" to manageText("manage.backup.file"),
            "count" to manageText("manage.backup.count", "count" to SettingsBackup.of(status, now()).entries.size),
            "href" to DOWNLOAD, "download" to manageText("manage.backup.download"), "without" to manageText("manage.backup.without"),
            "restore" to manageText("manage.backup.restore"), "action" to "$UPLOAD?csrf=${viewer.csrf}", "field" to FIELD,
            "choose" to manageText("manage.backup.choose"), "review" to manageText("manage.backup.review"), "first" to manageText("manage.backup.first"),
        )
        return pages.backup(status, viewer, HTML.fill("head", "title" to manageText("manage.nav.backup"), "intro" to manageText("manage.backup.intro")) +
            err + cards + HTML.fill("style"))
    }

    private fun result(w: Waiting, viewer: ManagePages.Viewer): String {
        val r = w.result ?: return ""
        return HTML.fill("done", "text" to manageText("manage.backup.done", "count" to r.done)) +
            (if (r.restart) HTML.fill("restart", "text" to manageText("manage.section.restartHint"), "csrf" to viewer.csrf, "label" to manageText("manage.section.restart")) else "") +
            if (r.problems.isEmpty()) "" else card(manageText("manage.backup.problems"), "", r.problems.joinToString("") { (label, why) -> line(label, why) })
    }

    /** What the file would change, as checkboxes, then what it can't and why. */
    private fun review(w: Waiting, status: PanelStatus, session: String, viewer: ManagePages.Viewer): String {
        val plan = w.backup.plan(status)
        fun rows(vararg states: SettingsBackup.State) = plan.rows.filter { it.state in states }
        val changes = rows(SettingsBackup.State.CHANGE)
        val own = rows(SettingsBackup.State.OWN)
        val rest = rows(SettingsBackup.State.LATER, SettingsBackup.State.SIGN_IN, SettingsBackup.State.ADDRESS, SettingsBackup.State.CANT, SettingsBackup.State.MISSING)
        fun pick(r: SettingsBackup.Row): String {
            val q = r.ask
            return HTML.fill(
                "pick", "id" to r.id.toString(), "label" to r.label, "change" to manageText("manage.backup.change", "now" to r.now, "then" to r.then),
                "checked" to if (q == null && r.state == SettingsBackup.State.CHANGE) " checked" else "",
                "ask_html" to if (q == null) "" else HTML.fill("ask", "id" to r.id.toString(), "title" to q.title, "detail" to q.detail,
                    "answer" to ask(session, r.entry.section, r.entry.key, r.entry.value)),
            )
        }
        val saved = w.backup.savedMs?.let { manageText("manage.backup.saved", "date" to pages.date(it), "version" to w.backup.version) }.orEmpty()
        val title = if (w.backup.name.isBlank()) manageText("manage.nav.backup") else manageText("manage.backup.from", "name" to w.backup.name)
        val same = if (plan.same == 0) "" else note(manageText("manage.panels.same", "n" to plan.same, "count" to plan.same))
        val nothing = if (changes.isEmpty() && own.isEmpty()) note(manageText("manage.backup.nothing")) else ""
        val body = card(title, saved, nothing + changes.joinToString("", transform = ::pick) + same) +
            (if (own.isEmpty()) "" else card(manageText("manage.backup.own"), "", note(manageText("manage.backup.ownHint")) + own.joinToString("", transform = ::pick))) +
            if (rest.isEmpty()) "" else card(manageText("manage.backup.rest"), "", rest.joinToString("") { line(it.label, why(it)) })
        return HTML.fill(
            "review", "action" to RESTORE, "csrf" to viewer.csrf, "token" to w.token, "body_html" to body, "cancel" to CANCEL,
            "leave" to if (w.result == null) manageText("manage.cancel") else manageText("manage.backup.close"),
            "submit_html" to if (changes.isEmpty() && own.isEmpty()) "" else HTML.fill("submit", "primary" to if (w.result?.restart == true) "" else " primary", "label" to manageText("manage.backup.apply")),
        )
    }

    private fun why(r: SettingsBackup.Row) = when (r.state) {
        SettingsBackup.State.LATER -> manageText("manage.backup.later")
        SettingsBackup.State.SIGN_IN -> manageText("manage.backup.signIn")
        SettingsBackup.State.ADDRESS -> manageText("manage.backup.address")
        SettingsBackup.State.CANT -> manageText("manage.backup.cant")
        else -> manageText("manage.backup.missing")
    }

    private fun card(title: String, side: String, rows: String) = HTML.fill("card", "title" to title, "side" to side, "rows_html" to rows)
    private fun line(label: String, text: String) = HTML.fill("line", "label" to label, "text" to text)
    private fun note(text: String) = HTML.fill("note", "text" to text)

    private fun html(status: Int, html: String) = HttpResponse.html(status, html, PageShell.securityHeaders())

    private fun token(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    companion object {
        const val PATH = "/${ManagePages.BACKUP}"
        const val DOWNLOAD = "$PATH/settings.json"
        const val UPLOAD = "$PATH/upload"
        const val RESTORE = "$PATH/restore"
        const val CANCEL = "$PATH/cancel"

        /** The upload form's file. */
        const val FIELD = "backup"
        private const val GONE = "gone"

        /** How long a file waits since the browser last restored from it, and how many wait at once. */
        const val KEEP_MS = 30 * 60_000L
        private const val MAX_WAITING = 8

        /** A wrong file up to this size is read to its end and dropped; a larger one isn't read at all. */
        private const val MAX_DRAIN = 32L * 1024 * 1024

        private val HTML = Fragments("/dev/glassworks/manage/backup.html")
    }
}
