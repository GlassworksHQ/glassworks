/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.PageShell
import java.net.URI
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The panel's Manage page at `http://<panel>:8099/` (#33). It shares the port with the QR-code pages:
 * [qrPaths] and, until the panel is set up ([setUp]), `/` go to [qr] untouched and need no session.
 * Everything else needs a signed-in browser.
 *
 * Signing in: with Home Assistant ([HaSignIn]: local HA only, admins only, HA's token revoked at once), or
 * with the code on the panel's screen ([PanelCode]). Either gives the browser this page's own session
 * ([SessionStore]): an HttpOnly, SameSite=Strict cookie, for 30 days when remembered.
 *
 * Every POST must come from this page: its `Origin` is the panel's own, and a signed-in one carries the
 * session's CSRF token. A dangerous action (reboot) also needs the code the panel shows at that moment.
 * Pure JVM; tests drive [handle].
 */
class ManageServer(
    private val host: ManageHost,
    /** The HA address the panel uses, or null. Sessions are tied to it. */
    private val haBase: () -> String?,
    /** Setup is done: `/` is the Manage page, not the QR sign-in. */
    private val setUp: () -> Boolean,
    private val sessions: SessionStore,
    internal val code: PanelCode,
    private val log: ManageLog,
    private val qrPaths: Set<String>,
    private val qr: (HttpRequest) -> HttpResponse,
    /**
     * The panel's own addresses and names, lowercase, without a port or brackets: its IP addresses, its
     * mDNS name. The page answers only to these (DNS rebinding, including a spoofed `.local` answer).
     */
    private val ownHosts: () -> Set<String>,
    internal val pages: ManagePages = ManagePages(),
    private val event: (String) -> Unit = {},
    /** How long a settings change may take before the page answers "still applying" (the radio's off waits on the radio). */
    private val saveWaitMs: Long = SAVE_WAIT_MS,
    /** A monotonic clock in ms for the questions' expiry: a wall clock that jumps (NTP, a time zone) mustn't stretch or cut it. */
    private val monoMs: () -> Long = { System.nanoTime() / 1_000_000 },
    /** All panels' scripts by file name ([ManagePages.PANELS_SCRIPT]), or null when this build has none (#466). */
    private val scripts: (String) -> ByteArray? = { null },
    /** Runs [stop]'s last revokes off the caller's thread (it may be the main thread); tests run them at once. */
    private val background: (() -> Unit) -> Unit = { work -> Thread(work, "gw-manage-stop").apply { isDaemon = true }.start() },
    /** "Allow a new computer" on the Security page, where the app can answer adb's question (#435); null elsewhere. */
    private val usb: ManageUsbDebugging? = null,
) {
    private val random = SecureRandom()

    /** A question's answer (#269 verifier): the change it asked about, for one session, until it runs out. */
    private data class Asked(val session: String, val section: String, val key: String, val value: String, val untilMs: Long)

    /** The questions the page has shown, by their one-shot token. */
    private val asked = java.util.concurrent.ConcurrentHashMap<String, Asked>()

    /** A token for the question about [value] at [key]: the dialog's form sends it back with the answer. */
    private fun ask(session: String, section: String, key: String, value: String): String {
        val now = monoMs()
        asked.entries.removeIf { it.value.untilMs < now }
        // A browser can't pile questions up: the oldest go first.
        while (asked.size >= MAX_ASKED) asked.entries.minByOrNull { it.value.untilMs }?.let { asked.remove(it.key) } ?: break
        val b = ByteArray(18).also(random::nextBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        asked[token] = Asked(session, section, key, value, now + ASK_MS)
        return token
    }

    /** A session that ended (signed out, run out): its questions go with it. */
    private fun endSession(session: String) {
        asked.entries.removeIf { it.value.session == session }
    }

    /**
     * A factory reset (#33): signs every browser out, the one that asked for it too, and ends in Home Assistant the
     * sign-ins All panels kept for them. False when the sign-outs couldn't be saved: they hold until the app restarts.
     */
    fun signOutAll(): Boolean {
        val (ids, saved) = sessions.revokeAll()
        ids.forEach { endSession(it) }
        event("Every browser was signed out (factory reset)")
        return saved != SessionStore.Revoked.NOT_SAVED
    }

    /** How many questions wait for [session]'s answer (tests). */
    fun questionsWaiting(session: String): Int = asked.values.count { it.session == session }

    /**
     * Whether [token] answers the question about exactly this change for this session. Used up either way: a
     * replayed or a stale answer asks again. A form with `confirmed=1` and no token is no answer.
     */
    private fun answered(token: String?, session: String, section: String, key: String, value: String): Boolean {
        if (token.isNullOrEmpty()) return false
        val a = asked.remove(token) ?: return false
        return a.untilMs >= monoMs() && a == a.copy(session = session, section = section, key = key, value = value)
    }

    fun handle(req: HttpRequest): HttpResponse {
        // First, for the QR pages too: a page on another site whose name resolves here (DNS rebinding) mustn't start or
        // finish the panel's sign-in either. Every QR code names the panel by one of its own addresses.
        if (!hostAllowed(req.headers["host"], ownHosts())) return HttpResponse.text(400, manageText("manage.error.address"))
        if (req.path in qrPaths) return qrPage(req)
        // Before setup, / is the QR sign-in, except for a browser already signed in to Manage (with the code).
        if (req.path == "/" && !setUp() && sessions.lookup(req.cookies[SESSION], haBase()) == null) return qrPage(req)
        if (req.path.startsWith(SCRIPTS)) return script(req.path.removePrefix(SCRIPTS))
        if (req.method != "GET" && req.method != "HEAD" && req.method != "POST") return HttpResponse.text(405, manageText("manage.error.notAllowed"))
        if (req.method == "POST" && !sameOrigin(req)) return HttpResponse.text(403, manageText("manage.error.form"))
        val session = sessions.lookup(req.cookies[SESSION], haBase())
        // Back from the reload in signedOut() with the cookie: the same page, without the mark.
        // safeNext: a path on this panel only (`//host/` would leave it).
        if (session != null && req.method == "GET" && req.query[RELOADED] != null) return HttpResponse.seeOther(safeNext(withoutMark(req)))
        return when (req.path) {
            "/favicon.ico" -> HttpResponse.text(404, "")
            "/manage/code" -> if (req.method == "POST") codeSignIn(req) else codeDialog(req, null)
            "/manage/signout" -> post(req) { signOut(req, session) }
            else -> if (session == null) signedOut(req) else signedIn(req, session)
        }
    }

    // ------------------------------------------------------------------ the QR pages

    /** [req] carries a live session for this page (its cookie, for the Home Assistant the panel uses now). */
    fun signedIn(req: HttpRequest): Boolean = sessions.lookup(req.cookies[SESSION], haBase()) != null

    /** The QR pages as they are, with the way back to Manage in their header for a signed-in browser. */
    private fun qrPage(req: HttpRequest): HttpResponse {
        val r = qr(req)
        val signed = sessions.lookup(req.cookies[SESSION], haBase()) != null
        val right = if (signed) """<a class="to" href="/">${PageShell.esc(manageText("manage.signIn.title"))} <span aria-hidden="true">›</span></a>""" else ""
        return HttpResponse(r.status, r.headers, PageShell.fillHeaderSlot(r.body, right))
    }

    // ------------------------------------------------------------------ signing in

    private fun signedOut(req: HttpRequest): HttpResponse {
        // All panels' calls get an answer the page can read: a redirect is an error to it, which it would take for an outage.
        if (req.method == "POST") return HttpResponse.seeOther("/")
        // Arrived from another site (HA's "Visit"): the SameSite=Strict cookie stayed behind. Load the page again
        // from here, which is same-site, so the cookie comes. Browsers send Sec-Fetch-Site only to https and
        // loopback, never to the panel's http:// address on the LAN, so no header counts too, when no cookie came
        // at all. The mark keeps it to one reload: back without a session, it's the sign-in page.
        val site = req.headers["sec-fetch-site"]
        if (req.query[RELOADED] == null && req.cookies[SESSION] == null && (site == "cross-site" || site == null)) {
            val to = safeNext(withoutMark(req))
            return html(200, pages.bounce(name(), to + (if ('?' in to) "&" else "?") + "$RELOADED=1"))
        }
        return signInPage(req, safeNext(withoutMark(req)), null)
    }

    private fun signInPage(req: HttpRequest, next: String, problem: String?, status: Int = 200): HttpResponse {
        val extra = preCookie(req)
        return html(status, pages.signIn(name(), next, problem), extra = extra)
    }

    /** A script of the Manage pages (security.js): GET, no session (it holds nothing but code). */
    private fun script(name: String): HttpResponse {
        val bytes = name.takeIf { it in SCRIPT_FILES }?.let(scripts) ?: return HttpResponse.text(404, manageText("manage.error.notFound"))
        return HttpResponse(200, mapOf("Content-Type" to "text/javascript; charset=utf-8", "Cache-Control" to "no-cache", "X-Content-Type-Options" to "nosniff"), bytes)
    }

    private fun json(status: Int, body: JSONObject) = HttpResponse(status,
        mapOf("Content-Type" to "application/json; charset=utf-8", "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
        body.toString().toByteArray(Charsets.UTF_8))

    /** `/manage/code`, POST: show a code on the panel, or check the one typed. */
    private fun codeSignIn(req: HttpRequest): HttpResponse {
        val next = safeNext(req.form["next"])
        val remember = req.form["remember"] == "1"
        val (pre, cookie) = pre(req)
        val typed = req.form["code"]
        if (typed == null) {
            return when (val shown = code.show(PURPOSE_SIGN_IN, manageText("manage.code.purpose"), pre)) {
                is PanelCode.Show.Ok -> HttpResponse.seeOther("/manage/code?next=" + enc(next) + if (remember) "&remember=1" else "", cookie)
                is PanelCode.Show.Locked -> codeLocked(req, next, remember)
                is PanelCode.Show.Busy -> { capped(req, shown); codeDialog(req, busyText(shown), next, remember, 429) }
                PanelCode.Show.Unavailable -> {
                    event("The panel can't show a code (it may not draw over other apps)")
                    signInPage(req, next, if (haBase() != null) manageText("manage.code.instead") else NO_CODE, 503)
                }
            }
        }
        return when (val c = code.check(PURPOSE_SIGN_IN, pre, typed)) {
            PanelCode.Check.Ok -> {
                val (token, s) = sessions.create(null, SignedInWith.PANEL_CODE, SessionStore.browserName(req.headers["user-agent"]), remember, haBase())
                event("A browser signed in with the panel's code (${s.browser})")
                HttpResponse.seeOther(next, mapOf("Set-Cookie" to sessionCookie(token, remember) + "\n" + clearCookie(PRE)))
            }
            is PanelCode.Check.Wrong -> {
                event("Wrong code typed to sign in")
                codeDialog(req, if (c.triesLeft > 0) manageText("manage.code.wrong", "count" to c.triesLeft)
                    else manageText("manage.code.last"), next, remember, 401)
            }
            PanelCode.Check.NoCode -> codeDialog(req, manageText("manage.code.expired"), next, remember, 401)
            is PanelCode.Check.Locked -> codeLocked(req, next, remember)
        }
    }

    private fun codeLocked(req: HttpRequest, next: String, remember: Boolean) =
        codeDialog(req, manageText("manage.code.locked", "time" to hhmm(code.lockedUntil() ?: 0)), next, remember, 429)

    private fun codeDialog(req: HttpRequest, problem: String?, next: String = safeNext(req.query["next"]),
                           remember: Boolean = req.query["remember"] == "1", status: Int = 200): HttpResponse {
        val html = pages.codeDialog(
            name(), manageText("manage.code.enter"), manageText("manage.code.visible"), "/manage/code", manageText("manage.code.signIn"),
            "/", mapOf("next" to next) + if (remember) mapOf("remember" to "1") else emptyMap(), problem, danger = false,
        )
        return html(status, html, extra = preCookie(req))
    }

    private fun signOut(req: HttpRequest, session: Session?): HttpResponse {
        if (session == null) return HttpResponse.seeOther("/")
        if (!csrfOk(req, session)) return HttpResponse.text(403, manageText("manage.error.expired"))
        if (sessions.revoke(session.id) == SessionStore.Revoked.NOT_SAVED) return notSaved()
        endSession(session.id)
        event("${who(session)} signed out (${session.browser})")
        return HttpResponse.seeOther("/", mapOf("Set-Cookie" to clearCookie(SESSION)))
    }

    // ------------------------------------------------------------------ signed in

    private fun signedIn(req: HttpRequest, s: Session): HttpResponse {
        val viewer = ManagePages.Viewer(who(s), s.csrf, homeAssistant = s.with == SignedInWith.HOME_ASSISTANT)
        if (req.method == "POST") {
            if (!csrfOk(req, s)) return HttpResponse.text(403, manageText("manage.error.expired"))
            return posted(req, s, viewer)
        }
        val status = host.status()
        val path = req.path
        return when {
            path == "/" -> html(200, pages.overview(status, viewer, host.actions, notice(req.query["done"])))
            path == "/log" -> {
                val level = when (req.query["level"]) { "warning" -> LogEntry.Level.WARNING; "error" -> LogEntry.Level.ERROR; else -> LogEntry.Level.INFO }
                val q = req.query["q"].orEmpty().take(100)
                html(200, pages.log(status, viewer, log.read(level, q), level, q))
            }
            path == "/log/diagnostics.txt" -> diagnostics()
            path == "/security" -> securityResponse(200, status, viewer, s.id, notice(req.query["done"]), req.query["usb"])
            path == "/about" -> html(200, pages.about(status, viewer))
            path == "/confirm/reboot" -> html(200, rebootDialog(status, viewer, null))
            else -> {
                val edit = req.query["edit"]?.let { ManagePages.Dialog.Edit(it) }
                settingsPage(status, viewer, path.removePrefix("/"), dialog = edit, done = req.query["done"],
                    paused = req.query[ManagePages.LIVE_PARAM] == "off", mine = s.id)
                    ?: html(404, pages.notFound(status, viewer))
            }
        }
    }

    /** The Security page: the signed-in browsers ([mine] is this one's), the core's Security section, and this frame's cards. */
    private fun securityResponse(code: Int, status: PanelStatus, viewer: ManagePages.Viewer, mine: String, notice: String?,
                                 usbQuery: String? = null, dialog: ManagePages.Dialog? = null,
                                 problem: String? = null): HttpResponse {
        val body = pages.security(status, viewer, sessions.list(haBase()), mine, notice, more = usb?.cards(viewer, usbQuery).orEmpty(), dialog = dialog, problem = problem)
        if (usb == null) return html(code, body)
        return HttpResponse.html(code, body.inPanelLanguage(), PageShell.securityHeaders() + mapOf("Content-Security-Policy" to SECURITY_CSP))
    }

    /**
     * A pane's or a core section's page by [id], or null when the panel has no such page. The core's Security section
     * draws on the Security page, with the signed-in browsers; [mine] is the session that asks.
     */
    private fun settingsPage(status: PanelStatus, viewer: ManagePages.Viewer, id: String, dialog: ManagePages.Dialog? = null,
                             problem: String? = null, done: String? = null, code: Int = 200, problemSee: String? = null, paused: Boolean = false,
                             mine: String = ""): HttpResponse? {
        val pane = status.panes.firstOrNull { it.id == id }
        val section = status.sections.firstOrNull { it.id == (pane?.sectionId ?: id) }
        if (pane == null && section == null) return null
        // An edit link for an item the page doesn't have now, or one changed in its row (a switch, a slider), is the page itself.
        val shown = dialog?.takeIf { d ->
            val item = section?.let { ManageApi.find(it, d.key) }
            d is ManagePages.Dialog.Confirm || (item != null && item !is SettingsItem.Switch && item !is SettingsItem.Slider && item !is SettingsItem.Action)
        }
        if (pane == null && id == ManagePages.SECURITY) return securityResponse(code, status, viewer, mine, sectionNotice(done), dialog = shown, problem = problem)
        return html(code, pages.section(status, viewer, "/$id", pane?.title ?: section!!.title, pane?.state, section, pane?.links.orEmpty(),
            dialog = shown, problem = problem, restart = done == "restart", notice = sectionNotice(done), problemSee = problemSee, paused = paused))
    }

    private fun sectionNotice(done: String?): String? = when (done) {
        "gone" -> manageText("manage.change.gone")
        "pending" -> manageText("manage.change.pending")
        else -> null
    }

    /**
     * `/settings`, POST: change one item, as the panel's menu does (#242). The form names the section, the
     * item's key ([SettingsChange.changeable]) and the value; [SettingsChange.change] checks it and calls the
     * item's own save, on the panel's main thread ([ManageHost.onMain]). A switch or an action that asks first
     * on the panel asks here too, for either sign-in, and runs only when the dialog's one-shot `answer` comes
     * back for the same session and change.
     */
    private fun changeSetting(req: HttpRequest, s: Session, viewer: ManagePages.Viewer): HttpResponse {
        val status = host.status()
        val id = req.form["section"].orEmpty()
        val section = status.sections.firstOrNull { it.id == id } ?: return HttpResponse.seeOther("/")
        val page = "/" + (status.panes.firstOrNull { it.sectionId == id }?.id ?: id)
        val key = req.form["key"].orEmpty()
        val item = ManageApi.find(section, key) ?: return HttpResponse.seeOther("$page?done=gone")
        val what = ManageApi.what(section, key)
        if (item is SettingsItem.SignIn) return changeSignIn(req, s, viewer, page, key, what, item)
        // An action only a Home Assistant administrator may run here: never for the panel's code alone.
        if (item is SettingsItem.Action && item.needsHomeAssistant && s.with != SignedInWith.HOME_ASSISTANT) {
            event(ManageUsbDebugging.refusedWithoutHa(who(s), "run $what"))
            return settingsPage(status, viewer, page.removePrefix("/"), problem = manageText("manage.action.admin"), code = 403, mine = s.id)!!
        }
        // The time window's dialog sends On, From and To; the rest send their value as text. Trimmed here, as
        // SettingsChange.change trims it, so a padded value (" run ") can't skip the question (CodeRabbit on #331).
        val raw = (if (item is SettingsItem.TimeRange) (if (req.form["on"] == "1") "${req.form["from"].orEmpty()}-${req.form["to"].orEmpty()}" else "")
            else req.form["value"].orEmpty()).trim()
        // A change that asks first on the panel asks here too, and runs only with the answer to that question:
        // a one-shot token the dialog carries, for this session and this exact change (#269 verifier).
        val question = ManageApi.question(item, raw)
        val atPanel = item is SettingsItem.Action && item.needsCode && raw == SettingsItem.Action.RUN
        val confirmed = (question != null || atPanel) && answered(req.form["answer"], s.id, id, key, raw)
        if (question != null && !confirmed) {
            return settingsPage(status, viewer, page.removePrefix("/"), ManagePages.Dialog.Confirm(key, raw, question, ask(s.id, id, key, raw)), mine = s.id)!!
        }
        // Then, for an action that needs someone at the panel, the code it shows: the same one-shot answer binds the code to this change.
        if (atPanel) codeGate(req, s, viewer, id, key, page, item as SettingsItem.Action, confirmed)?.let { return it }
        val problem = apply(item, raw)
        val did = if (item is SettingsItem.Action) "ran" else "changed"
        if (problem == PENDING) {
            event("${who(s)} $did $what (still applying)")
            return HttpResponse.seeOther("$page?done=pending")
        }
        event(when {
            problem != null -> "${who(s)} couldn't ${if (item is SettingsItem.Action) "run" else "change"} $what: $problem"
            // A choice says what it is now: "Alex set Camera › Camera use to Presence + camera".
            item is SettingsItem.Choice -> "${who(s)} set $what to ${runCatching { item.options() }.getOrNull()?.firstOrNull { it.first == raw }?.second ?: raw}"
            else -> "${who(s)} $did $what"
        })
        if (problem == null) return HttpResponse.seeOther(if (SettingsChange.restarts(item)) "$page?done=restart" else page)
        // As the panel: a typed value, a duration, a choice or a window keeps its sheet open with why; the rest say it on the page.
        val dialog = if (item is SettingsItem.Switch || item is SettingsItem.Slider || item is SettingsItem.Action || (item is SettingsItem.Choice && (item.cards != null || item.swatch != null))) null
            else ManagePages.Dialog.Edit(key, problem, typed = raw.takeIf { item is SettingsItem.Text })
        // The link follows the page as it is now: the refusal came from the state the save saw, not the one posted against.
        val now = host.status()
        val see = (now.sections.firstOrNull { it.id == id }?.let { ManageApi.find(it, key) } as? SettingsItem.Switch)?.see
        return settingsPage(now, viewer, page.removePrefix("/"), dialog, problem = if (dialog == null) problem else null, code = 422, problemSee = see, mine = s.id)!!
    }

    /**
     * The panel's code before an action that needs someone at the panel ([SettingsItem.Action.needsCode]): null once the
     * code typed is right, else the page to answer with. Without a typed code (or with a stale answer) the panel shows a
     * code for this browser and this action, and the dialog asks for it, as Reboot does.
     */
    private fun codeGate(req: HttpRequest, s: Session, viewer: ManagePages.Viewer, section: String, key: String, page: String,
                         item: SettingsItem.Action, confirmed: Boolean): HttpResponse? {
        val purpose = "$PURPOSE_ACTION:$section/$key"
        val what = ManageApi.what(host.status().sections.first { it.id == section }, key)
        fun dialog(problem: String?, status: Int) = html(status, actionCodeDialog(viewer, s, section, key, page, item, problem))
        val typed = req.form["code"]
        if (typed == null || !confirmed) return when (val shown = code.show(purpose, item.title, s.id)) {
            is PanelCode.Show.Ok -> dialog(null, 200)
            is PanelCode.Show.Locked -> dialog(lockedText(), 429)
            is PanelCode.Show.Busy -> { capped(req, shown); dialog(busyText(shown), 429) }
            PanelCode.Show.Unavailable -> {
                event("${who(s)}: $what refused, the panel can't show a code")
                settingsPage(host.status(), viewer, page.removePrefix("/"), problem = manageText("manage.code.required", "title" to item.title), code = 503, mine = s.id)!!
            }
        }
        return when (val c = code.check(purpose, s.id, typed)) {
            PanelCode.Check.Ok -> null
            is PanelCode.Check.Wrong -> {
                event("Wrong code typed for $what")
                dialog(if (c.triesLeft > 0) manageText("manage.code.wrong", "count" to c.triesLeft) else manageText("manage.code.retry"), 401)
            }
            PanelCode.Check.NoCode -> dialog(manageText("manage.code.timeout"), 401)
            is PanelCode.Check.Locked -> dialog(lockedText(), 429)
        }
    }

    /** The code dialog over [page] for [item]: its answer is a fresh one-shot token for this session and this action. */
    private fun actionCodeDialog(viewer: ManagePages.Viewer, s: Session, section: String, key: String, page: String,
                                 item: SettingsItem.Action, problem: String?): String {
        val run = SettingsItem.Action.RUN
        val behind = settingsPage(host.status(), viewer, page.removePrefix("/"), mine = s.id)?.body?.toString(Charsets.UTF_8).orEmpty()
        return pages.codeDialog(name(), manageText("manage.code.enter"), manageText("manage.code.action", "title" to item.title),
            "/settings", item.confirm?.action ?: item.label, page,
            mapOf("csrf" to viewer.csrf, "section" to section, "key" to key, "value" to run, "answer" to ask(s.id, section, key, run)), problem,
            // An action that asks first costs something (the reset): its button is rose, as Reboot's.
            danger = item.confirm != null,
            behindHtml = behind.substringAfter("<body>").substringBeforeLast("</body>"))
    }

    /**
     * A sign-in's dialog: a user name and a new password, or Clear. The password is passed on to the item's
     * save and nowhere else: not to the Log, not back into the page when it didn't save. No route reads a
     * stored password back (maintainer, 2026-11-15).
     */
    private fun changeSignIn(req: HttpRequest, s: Session, viewer: ManagePages.Viewer, page: String,
                             key: String, what: String, item: SettingsItem.SignIn): HttpResponse {
        val clear = req.form["clear"] == "1"
        val problem = onMain { done ->
            if (clear) SettingsChange.clear(item, done) else SettingsChange.signIn(item, req.form["user"].orEmpty(), req.form["password"].orEmpty(), done)
        }
        val did = if (clear) "cleared $what" else "set $what"
        if (problem == PENDING) { event("${who(s)} $did (still applying)"); return HttpResponse.seeOther("$page?done=pending") }
        event(if (problem == null) "${who(s)} $did" else "${who(s)} couldn't change $what: $problem")
        if (problem == null) return HttpResponse.seeOther(page)
        return settingsPage(host.status(), viewer, page.removePrefix("/"), ManagePages.Dialog.Edit(key, problem), code = 422)!!
    }

    /** [SettingsChange.change] on the panel's main thread; its answer, or [PENDING] when it takes longer than a page should wait. */
    private fun apply(item: SettingsItem, raw: String): String? = onMain { done -> SettingsChange.change(item, raw, done) }

    /** Runs [f] on the panel's main thread and waits for its answer, or [PENDING] after [saveWaitMs]. */
    private fun onMain(f: (done: (String?) -> Unit) -> Unit): String? {
        val answered = CountDownLatch(1)
        val answer = AtomicReference<String?>()
        host.onMain { f { why -> if (answered.count > 0) { answer.set(why); answered.countDown() } } }
        return if (answered.await(saveWaitMs, TimeUnit.MILLISECONDS)) answer.get() else PENDING
    }

    private fun posted(req: HttpRequest, s: Session, viewer: ManagePages.Viewer): HttpResponse {
        val a = host.actions
        fun run(name: String, what: String, f: () -> String?): HttpResponse {
            val problem = f()
            event(if (problem == null) "${who(s)}: $what" else "${who(s)}: $what failed: $problem")
            return HttpResponse.seeOther(if (problem == null) "/?done=$name" else "/?done=failed")
        }
        return when (req.path) {
            "/action/reload" -> run("reload", "reload the dashboard", a::reloadDashboard)
            "/action/restart" -> run("restart", "restart the app", a::restartApp)
            "/action/update" -> run("update", "check for updates", a::checkForUpdates)
            "/action/reboot" -> {
                if (!a.canReboot) return HttpResponse.seeOther("/")
                // Rebooting takes the radio's network down for everyone: someone must be at the panel.
                when (val shown = code.show(PURPOSE_REBOOT, manageText("manage.code.reboot"), s.id)) {
                    is PanelCode.Show.Ok -> HttpResponse.seeOther("/confirm/reboot")
                    is PanelCode.Show.Locked -> html(429, rebootDialog(host.status(), viewer, lockedText()))
                    is PanelCode.Show.Busy -> { capped(req, shown); html(429, rebootDialog(host.status(), viewer, busyText(shown))) }
                    PanelCode.Show.Unavailable -> {
                        event("${who(s)}: reboot refused, the panel can't show a code")
                        HttpResponse.seeOther("/?done=nocode")
                    }
                }
            }
            "/confirm/reboot" -> when (val c = code.check(PURPOSE_REBOOT, s.id, req.form["code"].orEmpty())) {
                PanelCode.Check.Ok -> run("reboot", "reboot the panel", a::reboot)
                is PanelCode.Check.Wrong -> html(401, rebootDialog(host.status(), viewer,
                    if (c.triesLeft > 0) manageText("manage.code.wrong", "count" to c.triesLeft) else manageText("manage.code.retry")))
                PanelCode.Check.NoCode -> html(401, rebootDialog(host.status(), viewer, manageText("manage.code.timeout")))
                is PanelCode.Check.Locked -> html(429, rebootDialog(host.status(), viewer, lockedText()))
            }
            "/settings" -> changeSetting(req, s, viewer)
            ManageUsbDebugging.ALLOW, ManageUsbDebugging.REMOVE ->
                usb?.post(req.path, req.form, who(s), homeAssistant = s.with == SignedInWith.HOME_ASSISTANT) ?: HttpResponse.text(404, manageText("manage.error.notFound"))
            "/security/signout" -> {
                val id = req.form["id"].orEmpty()
                val target = sessions.list(haBase()).firstOrNull { it.id == id }
                if (sessions.revoke(id) == SessionStore.Revoked.NOT_SAVED) return notSaved()
                endSession(id)
                target?.let { event("${who(s)} signed out ${it.browser}") }
                if (id == s.id) HttpResponse.seeOther("/", mapOf("Set-Cookie" to clearCookie(SESSION)))
                else HttpResponse.seeOther("/security?done=signedout")
            }
            else -> HttpResponse.text(404, manageText("manage.error.notFound"))
        }
    }

    /** The panel couldn't store a sign-out: it holds until the app restarts, and the person should know. */
    private fun notSaved(): HttpResponse {
        event("A sign-out couldn't be saved; it holds until the app restarts")
        return HttpResponse.text(500, manageText("manage.auth.temporary"))
    }

    private fun rebootDialog(status: PanelStatus, viewer: ManagePages.Viewer, problem: String?): String =
        pages.codeDialog(name(), manageText("manage.code.enter"), manageText("manage.code.restart"),
            "/confirm/reboot", manageText("manage.code.reboot"), "/", mapOf("csrf" to viewer.csrf), problem, danger = true,
            // The overview the reboot was asked from, dimmed behind the dialog.
            behindHtml = pages.overview(status, viewer, host.actions, null).substringAfter("<body>").substringBeforeLast("</body>"))

    internal fun busyText(b: PanelCode.Show.Busy): String = when (b.why) {
        PanelCode.Why.SHOWING -> {
            val s = ((b.untilMs - System.currentTimeMillis() + 999) / 1000).coerceIn(1, 30)
            manageText("manage.code.showing", "count" to s)
        }
        PanelCode.Why.TOO_MANY -> manageText("manage.code.limit", "minutes" to code.showWindowMs / 60_000, "time" to hhmm(b.untilMs))
    }

    /** The cap on new codes was hit: worth a line in the Log, with who asked. */
    internal fun capped(req: HttpRequest, b: PanelCode.Show.Busy) {
        if (b.why == PanelCode.Why.TOO_MANY) event("Too many code requests: refused one from ${req.remote ?: "an unknown address"}")
    }

    internal fun lockedText() = manageText("manage.code.locked", "time" to hhmm(code.lockedUntil() ?: 0))

    private fun diagnostics(): HttpResponse {
        val now = System.currentTimeMillis()
        val text = buildString {
            append("Glassworks Panel diagnostics, ").append(Date(now)).append("\n\n")
            append(host.diagnostics()).append("\n\nLog, the last 7 days, newest first:\n")
            for (e in log.read(limit = 5000)) append(pages.time(e.timeMs)).append(' ').append(e.level.name[0]).append(' ').append(e.source).append(": ").append(e.text).append('\n')
        }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ENGLISH).format(Date(now))
        return HttpResponse(200, mapOf(
            "Content-Type" to "text/plain; charset=utf-8", "Cache-Control" to "no-store",
            "Content-Disposition" to "attachment; filename=\"glassworks-diagnostics-$stamp.txt\"",
        ) + PageShell.securityHeaders(), Redact.text(text).toByteArray(Charsets.UTF_8))
    }

    private fun notice(done: String?): String? = OverviewAction.entries.firstOrNull { it.key == done }?.started ?: when (done) {
        "reboot" -> manageText("manage.change.reboot")
        "signedout" -> manageText("manage.change.logout")
        "failed" -> manageText("manage.change.failed")
        "nocode" -> manageText("manage.code.rebootRequired")
        else -> null
    }

    // ------------------------------------------------------------------ checks and cookies

    /** POSTs only: the form came from this page (its Origin is the panel's own address). */
    private fun sameOrigin(req: HttpRequest): Boolean = sameOrigin(req.headers)

    private fun csrfOk(req: HttpRequest, s: Session): Boolean {
        val sent = req.form["csrf"] ?: return false
        return MessageDigest.isEqual(sent.toByteArray(), s.csrf.toByteArray())
    }

    private inline fun post(req: HttpRequest, f: () -> HttpResponse): HttpResponse =
        if (req.method == "POST") f() else HttpResponse.seeOther("/")

    /** The browser's pre-sign-in id (binds an HA sign-in or a code to it), and the cookie to set if it's new. */
    private fun pre(req: HttpRequest): Pair<String, Map<String, String>> {
        req.cookies[PRE]?.takeIf { it.length in 20..64 }?.let { return it to emptyMap() }
        val b = ByteArray(24).also(random::nextBytes)
        val v = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        return v to mapOf("Set-Cookie" to preCookieValue(v))
    }

    private fun preCookie(req: HttpRequest): Map<String, String> = pre(req).second

    // Lax: HA's redirect back is a top-level GET from another site, and it must carry this cookie.
    private fun preCookieValue(v: String) = "$PRE=$v; Path=/; HttpOnly; SameSite=Lax; Max-Age=1800"

    private fun sessionCookie(token: String, remember: Boolean) =
        "$SESSION=$token; Path=/; HttpOnly; SameSite=Strict" + if (remember) "; Max-Age=${30L * 24 * 3600}" else ""

    private fun clearCookie(name: String) = "$name=; Path=/; HttpOnly; SameSite=${if (name == SESSION) "Strict" else "Lax"}; Max-Age=0"

    internal fun html(status: Int, html: String, formTargets: List<String> = emptyList(), extra: Map<String, String> = emptyMap()) =
        HttpResponse.html(status, html.inPanelLanguage(), PageShell.securityHeaders("'self'" + formTargets.joinToString("") { " $it" }) + extra)

    internal fun who(s: Session) = s.user ?: manageText("manage.code.name")

    internal fun name() = host.name

    private fun hhmm(ms: Long) = SimpleDateFormat("HH:mm", Locale.ENGLISH).format(Date(ms))

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    companion object {
        const val SESSION = "gw_session"

        /** The query mark of the one reload a signed-out page from another site gets ([signedOut]). */
        const val RELOADED = "gw_reload"

        /** [req]'s path and query without the [RELOADED] mark. */
        fun withoutMark(req: HttpRequest): String {
            val q = req.query.filterKeys { it != RELOADED }
            return if (q.isEmpty()) req.path else req.path + "?" + q.entries.joinToString("&") { (k, v) -> dev.glassworks.web.HttpServer.enc(k) + "=" + dev.glassworks.web.HttpServer.enc(v) }
        }
        const val PRE = "gw_pre"

        /** How long a settings change may take before the answer is "still applying"; All panels' writes wait longer (#466). */
        const val SAVE_WAIT_MS = 20_000L

        /** Every panel's Manage page is on this port; All panels finds the others by it (#466). */
        const val PORT = 8099

        /** All panels' scripts, served from the panel's assets (`manage/`). */
        const val SCRIPTS = "/manage/js/"
        val SCRIPT_FILES = setOf("security.js")

        /** CSP for Manage → Security when ADB controls are present (permits same-origin [ManagePages.SECURITY_SCRIPT] only). */
        const val SECURITY_CSP = "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; img-src data:; base-uri 'none'; frame-ancestors 'none'; form-action 'self'"

        /** [apply]'s answer while a change is still running. */
        private const val PENDING = "\u0000pending"
        const val PURPOSE_SIGN_IN = "signin"
        const val PURPOSE_REBOOT = "reboot"
        /** A settings action that needs someone at the panel; the code's purpose names its section and key. */
        const val PURPOSE_ACTION = "action"

        /** How long a question's answer stays good, and how many may wait at once. */
        private const val ASK_MS = 5 * 60_000L
        private const val MAX_ASKED = 64
        private val NO_CODE: String get() = manageText("manage.code.unavailable")

        /**
         * True when the `Host` header names the panel itself: one of [own], with or without a port. Any other
         * name is refused, even one that resolves here (DNS rebinding) or a `.local` name someone else answers.
         */
        fun hostAllowed(host: String?, own: Set<String>): Boolean {
            val h = host?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 255 } ?: return false
            val name = when {
                // `[address]` or `[address]:port`, nothing else after the bracket: the whole header reaches pages
                // (LanSetup's Content-Security-Policy names it), so `[fd00::40]evil` or `[fd00::40];x` is refused.
                h.startsWith("[") -> {
                    val close = h.indexOf(']')
                    if (close <= 1 || !portOrNothing(h.substring(close + 1))) return false
                    h.substring(1, close)
                }
                h.count { it == ':' } == 1 -> h.substringBefore(':').takeIf { portOrNothing(h.substring(h.indexOf(':'))) && it.isNotEmpty() } ?: return false
                h.contains(':') -> return false
                else -> h
            }
            return name in own
        }

        /** Empty, or `:` and a port of 1 to 5 ASCII digits in 1..65535. */
        private fun portOrNothing(rest: String): Boolean {
            if (rest.isEmpty()) return true
            if (rest[0] != ':') return false
            val digits = rest.substring(1)
            if (digits.isEmpty() || digits.length > 5 || digits.any { it !in '0'..'9' }) return false
            return digits.toInt() in 1..65535
        }

        /** The request came from a page on this panel: its `Origin` is the panel's own address (header names lowercase). */
        fun sameOrigin(headers: Map<String, String>): Boolean {
            val origin = headers["origin"]
            val hostHeader = headers["host"] ?: return false
            if (origin == null) return headers["sec-fetch-site"] == "same-origin"
            return origin.equals("http://$hostHeader", ignoreCase = true)
        }

        /** Where to go after signing in: a path on this panel, never another site. */
        fun safeNext(next: String?): String {
            val n = next?.trim().orEmpty()
            if (!n.startsWith("/") || n.startsWith("//") || n.startsWith("/\\") || n.startsWith("/manage/") || n.length > 300) return "/"
            if (n.any { it.isWhitespace() || it.code < 0x20 }) return "/"
            return n
        }

        fun origin(url: String): String? = try {
            val u = URI(url.trim())
            if (u.scheme == null || u.rawAuthority == null) null else u.scheme.lowercase() + "://" + u.rawAuthority.lowercase()
        } catch (_: Exception) { null }
    }
}
