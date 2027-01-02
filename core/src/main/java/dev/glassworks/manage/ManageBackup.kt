/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.settings.CoreSettings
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
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The Manage page's Backup: the panel's settings as a file ([SettingsBackup]) to download, and a file to restore.
 *
 * A restore goes in steps. The upload is read and kept in memory for the browser that sent it, and the page shows what
 * would change, read from the panel each time. Then the picked changes are made, each as the settings pages make one
 * ([apply]); one that asks first on the panel needs its question's answer ([ask], [answered]). The file stays until the
 * person is done with it: what came up only after a change and asks first, or is one panel's own, is theirs to pick then.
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
    private val pause: (Long) -> Unit = Thread::sleep,
) {
    /** A file a browser is restoring. [token] changes with each restore, so a form sent twice restores once. */
    private class Waiting(val backup: SettingsBackup, @Volatile var token: String, @Volatile var at: Long, @Volatile var result: Result? = null)

    /** What the last restore did: how many it changed, what it couldn't (label to why), and whether some wait for a restart. */
    private class Result(val done: Int, val problems: List<Pair<String, String>>, val restart: Boolean,
        /** It turned a shard on or off: one that's on runs, and has its own settings, only once the app has restarted. */
        val shards: Boolean)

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

    private val reading = AtomicBoolean(false)

    /**
     * The upload, its body not yet read ([HttpRequest.bodyStream]): kept for [session], or [refused] with why not. One at a
     * time and within [ManageServer.UPLOAD_MS], since each holds one of the server's few workers while it comes in.
     */
    fun upload(req: HttpRequest, session: String, refused: (why: String) -> HttpResponse): HttpResponse {
        if (!reading.compareAndSet(false, true)) return refused(manageText("manage.auth.busy"))
        val bytes = try {
            req.bodyWithin(ManageServer.UPLOAD_MS)
            file(req)
        } catch (_: IOException) {
            return refused(manageText("manage.backup.cut"))
        } finally {
            reading.set(false)
        }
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

    /** Cancel on a review: the file it shows goes, never one uploaded since in another tab. */
    fun cancel(req: HttpRequest, session: String): HttpResponse {
        synchronized(waiting) { if (waiting[session]?.token == req.form["t"]) waiting.remove(session) }
        return HttpResponse.seeOther(PATH)
    }

    /** Makes the changes the form picked (`r<id>`), in the file's order: a pane's on/off comes before its settings. */
    fun restore(req: HttpRequest, session: String, who: String): HttpResponse {
        val w = waitingFor(session) ?: return HttpResponse.seeOther("$PATH?done=$GONE")
        synchronized(w) {
            // The same form again (a double click): the page shows what the first one did.
            if (req.form["t"] != w.token) return HttpResponse.seeOther(PATH)
            w.result = Restoring(w.backup, req.form, session, who, w.result?.restart == true).run()
            w.at = monoMs()
            w.token = token()
        }
        return HttpResponse.seeOther(PATH)
    }

    /**
     * One press of Restore. What the form picked is set, then the panel is read again: a change can bring up others that were
     * picked along ([SettingsBackup.State.LATER], [SettingsBackup.State.WITH]), or set one that was right back to something
     * else. Nothing is set that the review didn't list, or that turns out to be something else than it said there: for what the
     * panel didn't show yet, those were the file's own words, and the form says which ones were ([FILES]): the panel may have
     * changed since the page was made. It ends: a change is made once, and one the panel refused is tried once more, after
     * another went through.
     */
    private inner class Restoring(val backup: SettingsBackup, val form: Map<String, String>, val session: String, val who: String, var restart: Boolean) {
        private val first = backup.plan(host.status())
        private val listed = first.rows.filter { form["r${it.id}"] == "1" }.map { it.id }.toSet()
        private val done = HashSet<Int>()
        /** The sections something was set in: only those can bring up more. */
        private val changed = HashSet<String>()
        private val refused = HashMap<Int, Refusal>()
        private val theme = theme()
        private val sleep = sleep()
        private var count = 0

        private inner class Refusal(val label: String, val why: String, val after: Int, val again: Boolean)

        fun run(): Result {
            restoringCount.incrementAndGet()
            try {
                var plan = first
                var waits = WAITS
                while (true) {
                    val next = plan.rows.filter(::due)
                    next.forEach(::set)
                    // A pane starts and a shard draws its rows a moment after the change that does it.
                    if (next.isEmpty() && (waits-- == 0 || plan.rows.none(::coming))) break
                    if (next.isEmpty()) pause(WAIT_MS)
                    plan = backup.plan(host.status())
                }
                keepTheme()
                // Checked, and still not set: it never came up, or it's for the person to look at first.
                val left = plan.rows.filter { it.id in listed && it.id !in done && it.id !in refused }
                    .map { it.label to if (it.item == null) manageText("manage.backup.missing") else manageText("manage.backup.again") }
                return Result(count, refused.values.map { it.label to it.why } + left, restart, shards = restart && SHARDS_PAGE in changed)
            } finally {
                restoringCount.decrementAndGet()
            }
        }

        /** Checked, and it may still show up. The app's own sections have all they'll have the moment they're read again. */
        private fun coming(row: SettingsBackup.Row) =
            row.id in listed && row.id !in done && row.state in COMING && row.entry.section in changed && SettingsBackup.startsLater(row.entry)

        private fun due(row: SettingsBackup.Row): Boolean {
            if (row.item == null || row.id in done) return false
            refused[row.id]?.let { if (!it.again || it.after == done.size) return false }
            val words = form["w${row.id}"]
            return when {
                // "The same already" stays what it was, unless the page still listed it and the person left it out.
                row.id !in listed -> row.id in first.same && row.ask == null && words == null
                words == PANELS -> true
                // It was listed without its question, and in an older file without saying it's one panel's own: then it's for the person to pick now.
                else -> row.ask == null && (row.state == SettingsBackup.State.CHANGE || row.entry.own) && backup.asListed(row)
            }
        }

        private fun set(row: SettingsBackup.Row) {
            val e = row.entry
            if (row.ask != null && !answered(form["a${row.id}"], session, e.section, e.key, e.value)) {
                refused[row.id] = Refusal(row.label, manageText("manage.backup.askAgain"), done.size, again = false)
                return
            }
            val item = row.item ?: return
            val why = apply(item, e.value)
            if (why != null && why != pending) {
                log("$who couldn't change ${row.label} from a backup: $why")
                refused[row.id] = Refusal(row.label, why, done.size, again = row.id !in refused)
                return
            }
            done += row.id
            changed += e.section
            refused.remove(row.id)
            if (e.section == CoreSettings.SCREEN && e.key == CoreSettings.IDLE_KEY) keepSleep()
            if (why == pending) refused[row.id] = Refusal(row.label, manageText("manage.panels.pending"), done.size, again = false)
            else if (row.id in listed) { count++; restart = restart || SettingsChange.restarts(item) }
            log("$who changed ${row.label} from a backup" + if (why == pending) " (still applying)" else "")
        }

        /** The theme and its control now, or null on a panel without one. */
        private fun theme() = choice(CoreSettings.APPEARANCE, CoreSettings.THEME_KEY)

        /** Sleep mode, the same way. */
        private fun sleep() = choice(CoreSettings.SCREEN, CoreSettings.SLEEP_KEY)

        private fun choice(section: String, key: String) = ManageApi.copySections(host.status()).firstOrNull { it.id == section }
            ?.let { ManageApi.find(it, key) as? SettingsItem.Choice }?.let { it to it.value() }

        /**
         * A time to turn off after takes the screen out of None as it's set: not here, where a person left Sleep mode out. The
         * time stays for later. Right after it, or a screen nobody touched for that long would go off until the rest is set.
         */
        private fun keepSleep() {
            val was = sleep?.second ?: return
            if (first.rows.none { it.id !in listed && it.entry.section == CoreSettings.SCREEN && it.entry.key == CoreSettings.SLEEP_KEY }) return
            val (item, now) = sleep() ?: return
            if (now != was) apply(item, was)
        }

        /** The custom colors pick the Custom theme as they're set: not here, where a person left the theme out. */
        private fun keepTheme() {
            val was = theme?.second ?: return
            val set = backup.entries.filterIndexed { id, e -> id in done && e.section == CoreSettings.APPEARANCE }
            if (set.none { it.kind == "text" } || set.any { ManageApi.setLast(it.section, it.key) }) return
            val (item, now) = theme() ?: return
            if (now != was) apply(item, was)
        }
    }

    // ------------------------------------------------------------------ the page

    fun page(req: HttpRequest, session: String, viewer: ManagePages.Viewer, problem: String? = null): HttpResponse =
        html(200, page(host.status(), viewer, session, problem ?: if (req.query["done"] == GONE) manageText("manage.backup.expired") else null))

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
        fun isOwn(r: SettingsBackup.Row) = r.state == SettingsBackup.State.OWN || r.entry.own
        val (own, changes) = rows(SettingsBackup.State.CHANGE, SettingsBackup.State.LATER, SettingsBackup.State.WITH, SettingsBackup.State.OWN).partition(::isOwn)
        val rest = rows(SettingsBackup.State.SIGN_IN, SettingsBackup.State.ADDRESS, SettingsBackup.State.CANT, SettingsBackup.State.MISSING)
        fun pick(r: SettingsBackup.Row): String {
            val q = r.ask
            return HTML.fill(
                "pick", "id" to r.id.toString(), "words" to if (r.item == null) FILES else PANELS, "label" to r.label, "change" to when (r.state) {
                    SettingsBackup.State.LATER -> manageText("manage.backup.withPane", "then" to r.then)
                    SettingsBackup.State.WITH -> manageText("manage.backup.withOthers", "then" to r.then)
                    else -> manageText("manage.backup.change", "now" to r.now, "then" to r.then)
                },
                "checked" to if (q == null && !isOwn(r)) " checked" else "",
                "ask_html" to if (q == null) "" else HTML.fill("ask", "id" to r.id.toString(), "title" to q.title, "detail" to q.detail,
                    "answer" to ask(session, r.entry.section, r.entry.key, r.entry.value)),
            )
        }
        val saved = w.backup.savedMs?.let { manageText("manage.backup.saved", "date" to pages.date(it), "version" to w.backup.version) }.orEmpty()
        val title = if (w.backup.name.isBlank()) manageText("manage.nav.backup") else manageText("manage.backup.from", "name" to w.backup.name)
        val same = if (plan.same.isEmpty()) "" else note(manageText("manage.panels.same", "n" to plan.same.size, "count" to plan.same.size))
        val nothing = if (changes.isEmpty() && own.isEmpty()) note(manageText("manage.backup.nothing")) else ""
        val body = card(title, saved, nothing + changes.joinToString("", transform = ::pick) + same) +
            (if (own.isEmpty()) "" else card(manageText("manage.backup.own"), "", note(manageText("manage.backup.ownHint")) + own.joinToString("", transform = ::pick))) +
            if (rest.isEmpty()) "" else card(manageText("manage.backup.rest"), "", rest.joinToString("") { line(it.label, why(it, w.result)) })
        return HTML.fill(
            "review", "action" to RESTORE, "csrf" to viewer.csrf, "token" to w.token, "body_html" to body, "cancel" to CANCEL,
            "leave" to if (w.result == null) manageText("manage.cancel") else manageText("manage.backup.close"),
            "submit_html" to if (changes.isEmpty() && own.isEmpty()) "" else HTML.fill("submit", "primary" to if (w.result?.restart == true) "" else " primary", "label" to manageText("manage.backup.apply")),
        )
    }

    private fun why(r: SettingsBackup.Row, done: Result?) = when (r.state) {
        SettingsBackup.State.SIGN_IN -> manageText("manage.backup.signIn")
        SettingsBackup.State.ADDRESS -> manageText("manage.backup.address")
        SettingsBackup.State.CANT -> manageText("manage.backup.cant")
        else -> if (done?.shards == true && r.entry.section.startsWith(SHARD_SECTION)) manageText("manage.backup.afterRestart") else manageText("manage.backup.missing")
    }

    private fun card(title: String, side: String, rows: String) = HTML.fill("card", "title" to title, "side" to side, "rows_html" to rows)
    private fun line(label: String, text: String) = HTML.fill("line", "label" to label, "text" to text)
    private fun note(text: String) = HTML.fill("note", "text" to text)

    private fun html(status: Int, html: String) = HttpResponse.html(status, html, PageShell.securityHeaders())

    private fun token(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    companion object {
        private val restoringCount = java.util.concurrent.atomic.AtomicInteger(0)

        /** True while a backup restore is applying settings: switches defer restarting to the restore summary. */
        val restoring: Boolean get() = restoringCount.get() > 0

        /** Runs [block] marked as an active restore (for unit tests). */
        internal inline fun <T> whileRestoring(block: () -> T): T {
            restoringCount.incrementAndGet()
            return try { block() } finally { restoringCount.decrementAndGet() }
        }

        /** A shard's own settings page starts with this ([dev.glassworks.manage.SHARDS_PAGE] lists them all). */
        private const val SHARD_SECTION = "shard_"

        const val PATH = "/${ManagePages.BACKUP}"
        const val DOWNLOAD = "$PATH/settings.json"
        const val UPLOAD = "$PATH/upload"
        const val RESTORE = "$PATH/restore"
        const val CANCEL = "$PATH/cancel"

        /** The upload form's file. */
        const val FIELD = "backup"
        private const val GONE = "gone"

        /** Whose words the review had for a row (`w<id>` in its form): this panel's, or the file's while the panel didn't show it. */
        private const val PANELS = "panel"
        private const val FILES = "file"

        /** What a restore waits for after a change, and how long in all: 3 s. */
        private val COMING = setOf(SettingsBackup.State.LATER, SettingsBackup.State.WITH, SettingsBackup.State.MISSING)
        private const val WAITS = 15
        private const val WAIT_MS = 200L

        /** How long a file waits since the browser last restored from it, and how many wait at once. */
        const val KEEP_MS = 30 * 60_000L
        private const val MAX_WAITING = 8

        /** A wrong file up to this size is read to its end and dropped; a larger one isn't read at all. */
        internal const val MAX_DRAIN = 32L * 1024 * 1024

        private val HTML = Fragments("/dev/glassworks/manage/backup.html")
    }
}
