/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.manage

import dev.glassworks.pane.SettingsChange
import dev.glassworks.pane.SettingsItem
import dev.glassworks.settings.CoreSettings
import dev.glassworks.settings.PinLock
import dev.glassworks.settings.WifiSettings
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.PageIcon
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The panel's Manage page at `http://<panel>:8099/` (#33). It shares the port with the QR-code pages:
 * [qrPaths] and, until the panel is set up ([setUp]), `/` go to [qr] untouched and need no session.
 * Everything else needs a signed-in browser.
 *
 * Signing in: with Home Assistant ([HaSignIn]: local HA only, admins only, HA's token in memory only and for [KEEP_MS] at most), or
 * with the code on the panel's screen ([PanelCode]), then the PIN if one is set ([ManagePin]). Either gives the browser this page's own session
 * ([SessionStore]): an HttpOnly, SameSite=Strict cookie, for 30 days when remembered.
 *
 * Every POST must come from this page: its `Origin` is the panel's own, and a signed-in one carries the
 * session's CSRF token. Sensitive actions re-verify that a Home Assistant session still belongs to an administrator
 * (no panel code needed); sessions signed in with the panel's code still confirm with a code on the panel.
 * Pure JVM; tests drive [handle].
 */
class ManageServer(
    private val host: ManageHost,
    /** The HA address the panel uses, or null. Sessions are tied to it. */
    /** The panel's Home Assistant address, whichever it is now. Everything below asks [haBase] instead. */
    address: () -> String?,
    /** Setup is done: `/` is the Manage page, not the QR sign-in. */
    private val setUp: () -> Boolean,
    private val sessions: SessionStore,
    internal val code: PanelCode,
    private val signIn: HaSignIn,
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
    /** All panels' scripts by file name ([ManagePages.PANELS_SCRIPT]), the pages' font and their icons ([PageIcon]), or null when this build has none (#466). */
    private val scripts: (String) -> ByteArray? = { null },
    /** How often kept Home Assistant sign-ins of ended sessions are revoked, off the request threads; 0 for never (tests call [sweep]). */
    sweepMs: Long = 60_000,
    /** Runs [stop]'s last revokes off the caller's thread (it may be the main thread); tests run them at once. */
    private val background: (() -> Unit) -> Unit = { work -> Thread(work, "gw-manage-stop").apply { isDaemon = true }.start() },
    /** "Allow a new computer" on the Security page, where the app can answer adb's question (#435); null elsewhere. */
    private val usb: ManageUsbDebugging? = null,
    /** Installing and updating shards on the Shards page (#940); null leaves them out. */
    private val shards: ManageExtensions? = null,
    /** The PIN the code sign-in asks for too, while one is set; null for none. */
    pin: PinLock? = null,
    /** Enrolled per-panel API clients (#4812); in-memory by default for tests that don't persist them. */
    private val clients: ClientStore = ClientStore(null),
    /** Persistent idempotency journal for Manage API retries (#4812). */
    private val idempotency: ApiIdempotency = ApiIdempotency(null),
    /** What MCP clients' registrations are signed with ([ManageOAuth]). */
    oauthKey: OAuthKey = OAuthKey(null),
    /** Wall clock for client/enrollment expiry and API timestamps. */
    private val wallClock: () -> Long = System::currentTimeMillis,
    /**
     * Which start of the panel [monoMs] counts from, so a time from before an app restart still means something after it;
     * null where that can't be told, and then none is used.
     */
    private val boot: () -> Int? = { null },
) {
    private val random = SecureRandom()

    /** Names this start of the page, for All panels to tell that the app restarted under it. Nothing is opened with it. */
    private val run = ByteArray(6).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    private val pin = ManagePin(pin, monoMs)

    /**
     * The panel's Home Assistant, which vouches for people here: null while it isn't the one the settings PIN was set with
     * ([PinLock.trustsHome]), as for a panel with none, so pointing the panel at another one gets nobody around the PIN.
     */
    private val haBase: () -> String? = { address()?.takeIf { pin?.trustsHome() != false } }

    /**
     * The requests whose body the server streams to this page instead of reading it ([dev.glassworks.web.HttpServer]'s
     * `streamed`): a shard's or a backup's upload, which [handle] checks before reading a byte of it.
     */
    fun streams(req: HttpRequest): Boolean = req.method == "POST" &&
        (refusesShardPost(req.path) || req.path == shards?.uploadPath || req.path == ManageBackup.UPLOAD)

    /** A Home Assistant token another panel's page brings, checked with this panel's own Home Assistant (#466). */
    /**
     * Home Assistant calls on the web server's threads (All panels' renewals and sign-outs, other panels' token checks)
     * share these few slots, fewer than its four workers: Home Assistant slow to answer leaves the rest of the Manage page
     * a worker. One that finds them full answers "busy, try again" (CodeRabbit on #534).
     */
    private val haCalls = java.util.concurrent.Semaphore(MAX_HA_CALLS)

    private val tokens = HaTokenCheck(signIn.gateway, haBase, signIn::isLocal, monoMs, asking = haCalls)

    private val handoffs = PerAddress(HANDOFFS_PER_WINDOW, HANDOFF_WINDOW_MS)

    private val fleet = ManageFleet(host, event, ::apply, PENDING)

    /** Remote control of this panel's screen, from its own page only. */
    private val remote = ManageRemote(host, fleet, event, monoMs, later = { ms, f -> if (sweepMs > 0 && !stopping) clock.schedule({ runCatching(f) }, ms, TimeUnit.MILLISECONDS) })

    /** Its checks' own thread: Home Assistant slow to take a revoke mustn't keep the panel's banner up. Made on first use. */
    private val clockMade = lazy { java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "gw-manage-remote").apply { isDaemon = true } } }
    private val clock by clockMade

    /** Home Assistant said at [atMs] that a session's person is an administrator; it's asked again from [againAt]. */
    private class Confirmed(val atMs: Long, val againAt: Long)

    /** The last such yes, by session. Its lock also guards the copy in [sessions] ([lastYes]), and is taken before theirs. */
    private val confirmed = java.util.concurrent.ConcurrentHashMap<String, Confirmed>()

    /** How many times Home Assistant said no ([noLonger]). */
    private val refusals = java.util.concurrent.atomic.AtomicLong()

    /** Pending owner-approved Manage API client enrollment requests (#4812). */
    internal val pendingEnrollments = PendingEnrollments(clock = wallClock)

    private val api = ManageApi(
        host = host, check = tokens, haBase = haBase, apply = ::apply, pending = PENDING, event = event,
        ask = ::ask, answered = ::answered, fleet = fleet,
        checkAnswer = ::checkAnswer, askTicket = ::askWithExpiry,
        clients = clients, enrollments = pendingEnrollments, idempotency = idempotency,
        log = log, clock = wallClock, monoMs = monoMs,
    )

    /** The MCP Server shard's port, while it runs and points its clients to [oauth]. */
    private fun mcpPort(): Int? = host.shardDiagnostics().firstOrNull { it.id == ManageApi.MCP_SERVICE && it.running }?.snapshot?.fields
        ?.takeIf { it[ManageOAuth.SHARD_FIELD] == ManageOAuth.SHARD_VALUE && it["listening"] == "true" }?.get("port")?.toIntOrNull()

    /** The sign-in MCP clients find by themselves. */
    private val oauth = ManageOAuth(
        clients = clients, key = oauthKey, haBase = haBase, mcpPort = ::mcpPort, ownHosts = ownHosts,
        problem = { _, why -> html(400, PageShell.qrPage(name(), manageText("manage.oauth.problem"), PageShell.esc(why), PageShell.Look.PROBLEM)) },
        event = event, monoMs = monoMs,
    )

    private val backup = ManageBackup(host, pages, event, ::apply, PENDING, ::ask, ::answered, monoMs)

    /** A question's answer (#269 verifier): the change it asked about, for one session, until it runs out. */
    private data class Asked(val session: String, val section: String, val key: String, val value: String, val untilMs: Long)

    /** The questions the page has shown, by their one-shot token. */
    private val asked = java.util.concurrent.ConcurrentHashMap<String, Asked>()
    /** Bounded set of recently expired confirmation tokens so API clients get `approval_expired` instead of generic mismatch. */
    private val expiredAsked = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    /** A token for the question about [value] at [key]: the dialog's form sends it back with the answer. */
    private fun ask(session: String, section: String, key: String, value: String): String =
        askWithExpiry(session, section, key, value).first

    private fun askWithExpiry(session: String, section: String, key: String, value: String): Pair<String, Long> {
        val now = monoMs()
        val expired = asked.entries.filter { it.value.untilMs < now }.map { it.key }
        for (k in expired) {
            if (asked.remove(k) != null) rememberExpiredAsk(k)
        }
        // A browser can't pile questions up: the oldest go first.
        while (asked.size >= MAX_ASKED) asked.entries.minByOrNull { it.value.untilMs }?.let { asked.remove(it.key) } ?: break
        val token = newToken()
        asked[token] = Asked(session, section, key, value, now + ASK_MS)
        return token to (wallClock() + ASK_MS)
    }

    /** A name nobody guesses. */
    private fun newToken(): String = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(18).also(random::nextBytes))

    private fun rememberExpiredAsk(token: String) {
        synchronized(expiredAsked) {
            expiredAsked += token
            while (expiredAsked.size > MAX_ASKED) expiredAsked.remove(expiredAsked.first())
        }
    }

    /**
     * Each Home Assistant sign-in kept for a Manage session (#466), by that session: in memory only, and for [KEEP_MS] at
     * most ([keep], [dropEnded]). Before an app restart they're ended in HA ([stopNow]), but for one All panels is using
     * ([inUse]), which that page brings back after it ([haKeep]).
     */
    private val kept = java.util.concurrent.ConcurrentHashMap<String, HaSignIn.Kept>()

    /** Keeps [k] for the session [id], for [forMs] and never longer than [KEEP_MS]. */
    private fun keep(id: String, k: HaSignIn.Kept, forMs: Long = KEEP_MS) { had += id; kept[id] = timed(k, forMs) }

    /** Sessions this start of the app had a sign-in for: only for those can All panels' Sign out say that none left means it's ended. */
    private val had: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** [k] is in its last minutes: nothing new starts with it, and the sweep ends it when its time is up. */
    private fun closing(k: HaSignIn.Kept) = k.untilMs - monoMs() <= LAST_MS

    /**
     * Sign-ins in their last minutes that another took the place of ([haKeep]), by their key in [unrevoked], `session~n`. All
     * panels may still be at work with a token from one: the sweep ends it when its time is up, or with its session.
     */
    private val outgoing: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private fun stillServes(key: String) = key in outgoing && key.substringBefore('~') in sessions.liveIds() &&
        unrevoked[key]?.let { monoMs() < it.untilMs } == true

    /** Ends what else waits in [unrevoked] for [session], beside its own entry; false when Home Assistant didn't confirm one. */
    private fun endOthersOf(session: String): Boolean = unrevoked.keys.toCollection(ArrayList()).filter { it.startsWith("$session~") }
        .map { key -> endKept(key).also { if (it != Ended.NOT_CONFIRMED) outgoing.remove(key) } }.none { it == Ended.NOT_CONFIRMED }

    private fun timed(k: HaSignIn.Kept, forMs: Long = KEEP_MS) = k.until(monoMs() + minOf(forMs, KEEP_MS))

    /**
     * 1.3.0-beta.2 kept a remembered browser's Home Assistant sign-in on disk, where only its cookie opens it. The browser
     * is back: the copy goes from the disk, and the sign-in serves for what's left of [KEEP_MS] since it was made, or ends
     * in Home Assistant now.
     */
    private fun takeOld(req: HttpRequest, s: Session) {
        if (s.sealed == null || stopping || leaving) return
        val k = sessions.takeSealed(req.cookies[SESSION] ?: return) ?: return
        if (moved(k)) return leftAtOldAddress()
        had += s.id
        val left = KEEP_MS - (wallClock() - s.createdMs)
        synchronized(grants) {
            // A clock set back since says nothing about its age: ended, then.
            if (left in 1..KEEP_MS && !kept.containsKey(s.id) && !unrevoked.containsKey(s.id)) return keep(s.id, k, left)
            queue(s.id, k)
        }
        background { logEnded(k, endKept(s.id), "from 1.3.0-beta.2") }
    }

    /**
     * An access token handed to All panels: for which session, out of which sign-in ([of], a hash), and when a page last used it
     * here. [asIs]: it's the sign-in's own token, the same in every tab. [pages]: the open pages that have it, as they said.
     */
    private class Lent(val session: String, val of: String, val asIs: Boolean, @Volatile var atMs: Long) {
        val pages = HashSet<String>()
    }

    /** Those tokens, by their hash, for as long as Home Assistant takes one. */
    private val lent = java.util.concurrent.ConcurrentHashMap<String, Lent>()

    /** Hands out [token], from the sign-in whose own token is [of], to [page]. */
    private fun lend(token: String, session: String, of: String, page: String): String {
        val now = monoMs()
        lent.values.removeAll { now - it.atMs > ACCESS_MS }
        // Home Assistant gives the same token twice within one second: then both pages have it.
        val from = SessionStore.hash(of)
        lent.compute(SessionStore.hash(token)) { _, was ->
            was?.takeIf { it.session == session && it.of == from } ?: Lent(session, from, asIs = token == of, now)
        }?.let { count(it, page) }
        return token
    }

    /**
     * All panels is open with a sign-in of [session], or with [k] itself, perhaps in the middle of something: it asks the
     * panels every minute.
     */
    private fun inUse(session: String, k: HaSignIn.Kept? = null): Boolean {
        val of = k?.let { SessionStore.hash(it.refreshToken) }
        return lent.values.any { it.session == session && (of == null || it.of == of) && monoMs() - it.atMs < IN_USE_MS }
    }

    /** [page] is open with [token]: loaded with it, also in a copy of a tab, or back from the browser's history. */
    private fun holds(token: String, session: String, page: String) {
        lent[SessionStore.hash(token)]?.takeIf { it.session == session }?.let { count(it, page) }
    }

    private fun count(l: Lent, page: String) = synchronized(l) {
        if (l.pages.size < MAX_PAGES) l.pages += page
        l.atMs = monoMs()
    }

    /**
     * [page] is gone: once no page is left with [token], a restart needn't keep its sign-in. Each page speaks for itself only,
     * so this may come later than the first word of the page that takes its place. A token that's the same in every tab isn't
     * let go of: a tab may have it without having said so. It counts as in use for [IN_USE_MS] after its last use.
     */
    private fun letGo(token: String, session: String, page: String) {
        val l = lent[SessionStore.hash(token)]?.takeIf { it.session == session && !it.asIs } ?: return
        synchronized(l) {
            if (l.pages.size < MAX_PAGES && l.pages.remove(page) && l.pages.isEmpty()) l.atMs = monoMs() - IN_USE_MS
        }
    }

    /** The page that asks, by the name it made up for itself; one that says none counts as one. */
    private fun pageOf(req: HttpRequest) = req.form["page"].orEmpty().take(32)

    /** What was typed in a form that waits for its browser to sign in again, by the session it has until then. */
    private val drafts = java.util.concurrent.ConcurrentHashMap<String, Draft>()

    /** Those whose browser has signed in, by its new session: shown once, on the page they were typed on. */
    private val signedInDrafts = java.util.concurrent.ConcurrentHashMap<String, Draft>()

    /**
     * What a form's answer has to say on the page it goes back to, once: why it didn't work, or a token just made. In memory
     * only, for that browser's session, and never itself in an address. Loading the page again neither shows it nor sends the form again.
     */
    internal class Flash(val to: String, val problem: String? = null, val token: String? = null, val signIn: Boolean = false)

    private class Waits(val session: String, val flash: Flash, val untilMs: Long)

    /** By a name of its own, which is all the address has of it: two tabs of one browser each get their own. */
    private val flashes = java.util.concurrent.ConcurrentHashMap<String, Waits>()

    /** Back to [f]'s page, which shows it ([shownOnce]). */
    internal fun backWith(s: Session, f: Flash): HttpResponse {
        flashes.entries.filter { it.value.session == s.id }.sortedByDescending { it.value.untilMs }.drop(MAX_FLASHES - 1).forEach { flashes.remove(it.key) }
        val id = newToken()
        flashes[id] = Waits(s.id, f, monoMs() + FLASH_MS)
        return HttpResponse.seeOther(f.to + (if ('?' in f.to) "&" else "?") + "$SAID=$id")
    }

    private fun shownOnce(req: HttpRequest, s: Session): Flash? {
        val id = req.query[SAID] ?: return null
        val w = flashes[id]?.takeIf { it.session == s.id } ?: return null
        if (req.method != "GET" || w.flash.to.substringBefore('?') != req.path || !flashes.remove(id, w)) return null
        return w.flash.takeIf { monoMs() < w.untilMs }
    }

    /**
     * A session that ended (signed out, run out): its questions go with it, and its kept sign-in is ended in HA. Off the
     * request's thread unless [now]: a sign-out doesn't wait for Home Assistant's answer. The sign-in is no longer
     * usable at once, and one HA doesn't take is tried again by the sweep (CodeRabbit on #534).
     */
    private fun endSession(session: String, now: Boolean = false) {
        asked.entries.removeIf { it.value.session == session }
        backup.forget(session)
        remote.end(session)
        confirmed.remove(session)
        drafts.remove(session)
        signedInDrafts.remove(session)
        flashes.values.removeAll { it.session == session }
        if (now) {
            val k = kept[session] ?: unrevoked[session]
            val ended = endKept(session)
            endOthersOf(session)
            leftFor.remove(session)
            had.remove(session)
            k?.let { logEnded(it, ended) }
            return
        }
        // One step under the lock: a forget that comes in between finds it in one map or the other, never in neither.
        val k = synchronized(grants) { kept.remove(session)?.also { queue(session, it) } }
        had.remove(session)
        if (k == null && outgoing.none { it.startsWith("$session~") }) return
        background { k?.let { logEnded(it, endKept(session)) }; endOthersOf(session); leftFor.remove(session) }
    }

    /**
     * One line in the Log for how a session's kept sign-in ended in Home Assistant, as it ends with the session (sign-out,
     * Security, running out): a sign-out that ends it says so, and one HA didn't confirm says that (2026-11-19 panel run:
     * a sign-out's delete left no trace either way). No token in it. A sign-in left at an old address has its own line.
     */
    private fun logEnded(k: HaSignIn.Kept, ended: Ended, which: String = "for a Manage session that ended") {
        val what = (if (k.made) "the long-lived Home Assistant token this panel made" else "the Home Assistant sign-in this panel kept") + " $which"
        when (ended) {
            Ended.DONE -> event("Home Assistant ended $what")
            Ended.NOT_CONFIRMED -> event("Home Assistant didn't confirm it ended $what; the panel tries again" +
                if (k.made) ", and HA ends it within a day anyway" else "")
            Ended.LEFT -> {}
        }
    }

    /**
     * Ends the Home Assistant sign-in kept under [id] (a session, or a grant no session took), in HA. The Manage session
     * and its questions stay (CodeRabbit on #534). False when HA didn't confirm it, also while another call (the sweep, a
     * second Try again) is still ending it: that one may fail yet, so this one can't say it's done.
     */
    private fun endKept(id: String, order: Long? = null): Ended {
        if (!ending.add(id)) return Ended.NOT_CONFIRMED
        try {
            val k = synchronized(grants) {
                // The sweep's pick: only if it's still the entry it picked, not one queued again since (CodeRabbit on #534).
                if (order != null && retryOrder[id] != order) return Ended.DONE
                kept.remove(id) ?: unrevoked.remove(id)?.also { retryOrder.remove(id) }
            } ?: return if (id in leftFor) Ended.LEFT else Ended.DONE
            if (moved(k)) { leftAtOldAddress(); leftFor += id; return Ended.LEFT }
            // The address is checked again before HA's second try too: the token never follows it to an old one.
            if (signIn.end(k) { !moved(k) }) return Ended.DONE
            if (moved(k)) { leftAtOldAddress(); leftFor += id; return Ended.LEFT }
            // HA didn't take the revoke: no longer usable, but kept aside to try again (Try again, the sweep).
            retryLater(id, k)
            return Ended.NOT_CONFIRMED
        } finally {
            ending.remove(id)
        }
    }

    /**
     * Sessions whose kept sign-in was left at an old address: a later Try again (the first answer lost) still says so,
     * not "done", until the session ends (CodeRabbit on #534).
     */
    private val leftFor: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** How [endKept] went: revoked in HA, left at an old HA address unrevoked, or not confirmed (tried again later). */
    private enum class Ended { DONE, LEFT, NOT_CONFIRMED }

    /** Sessions whose kept sign-in is being ended in Home Assistant right now: a restart waits for those too ([stopNow]). */
    private val ending: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Kept sign-ins whose revoke Home Assistant didn't take: not usable, tried again by [sweep] and by Try again. */
    private val unrevoked = java.util.concurrent.ConcurrentHashMap<String, HaSignIn.Kept>()

    /** Set by [stop]: a sign-in kept or left unrevoked after it goes to the last cleanup, not to a sweep that won't come. */
    @Volatile private var stopping = false

    /** During [stopNow]: the same for the moment before the app goes. The page goes on after, in case it doesn't. */
    @Volatile private var leaving = false

    /** Guards moving a grant between [kept] and [unrevoked], and saving it. Taken before [sessions]' own lock, never after. */
    private val grants = Any()

    /** Home Assistant refused [k] (revoked there, or run out): [session] keeps it no longer. */
    private fun dropRefused(session: String, k: HaSignIn.Kept) { synchronized(grants) { kept.remove(session, k) } }

    /** When each [unrevoked] entry was queued: the sweep tries the longest-waiting first, a few per pass. */
    private val retryOrder = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val queued = java.util.concurrent.atomic.AtomicLong()

    private fun queue(id: String, k: HaSignIn.Kept) {
        // Never over another one still waiting: that one stays tracked under a key of its own, and the sweep retries both.
        val order = queued.incrementAndGet()
        val key = if (unrevoked[id].let { it != null && it !== k }) "$id~$order" else id
        unrevoked[key] = k
        retryOrder[key] = order
    }

    private fun retryLater(id: String, k: HaSignIn.Kept) {
        synchronized(grants) { queue(id, k) }
        if (stopping) drain()
    }

    /** A sign-in came in while the page stops, or its app goes: nothing else would end it. */
    private fun drainIfGoing() { if (stopping || leaving) drain() }

    /** Ends, once more and through [run] (off this thread), every sign-in still kept or unrevoked, but those All panels is using. */
    private fun drain(run: (() -> Unit) -> Unit = background) {
        class Left(val id: String, val k: HaSignIn.Kept, val marked: Boolean)
        val left = ArrayList<Left>()
        // Marked as being ended at once, so that a second restart asked for meanwhile waits for them as well.
        fun take(id: String, k: HaSignIn.Kept) { left += Left(id, k, ending.add(id)) }
        synchronized(grants) {
            for (id in kept.keys.toCollection(ArrayList())) {
                // Its access token goes with it, and All panels may be halfway through an install on several panels with that
                // one. It stays in [kept], for a sign-out that's still being answered to end.
                if (inUse(id, kept[id])) logInUse()
                else kept.remove(id)?.let { take(id, it) }
            }
            for (id in unrevoked.keys.toCollection(ArrayList())) {
                // The same for one whose place was taken, if it's that one All panels is using.
                if (stillServes(id) && inUse(id.substringBefore('~'), unrevoked[id])) { logInUse(); continue }
                outgoing.remove(id)
                retryOrder.remove(id)
                unrevoked.remove(id)?.let { take(id, it) }
            }
        }
        if (left.isEmpty()) return
        run {
            for (l in left) try { endLast(l.id, l.k) } finally { if (l.marked) ending.remove(l.id) }
        }
    }

    private fun logInUse() = logEvent("All panels is using a browser's Home Assistant sign-in, so it isn't ended as the page stops; All panels brings it back")

    /** The last try: one HA doesn't take stays in HA, and the Log says where to remove it (CodeRabbit on #534). */
    private fun endLast(id: String, k: HaSignIn.Kept) {
        if (moved(k)) return leftAtOldAddress()
        if (runCatching { signIn.end(k) { !moved(k) } }.getOrDefault(false)) return
        if (moved(k)) return leftAtOldAddress()
        event("Home Assistant didn't confirm it ended a Manage sign-in as the page stopped. It stays under that person's profile in Home Assistant (Security, Refresh tokens) until removed there.")
        // The app may not go after all (a reboot Android refused): then the sweep tries it again.
        if (!stopping) retryLater(id, k)
    }

    /**
     * Whether [k] came from another Home Assistant address than the panel's now. Its refresh token never goes to the old
     * address: whatever answers there now may not be that Home Assistant. The panel's own sign-in does the same
     * (`HaAuth.signOut`: "Home Assistant moved, so no revoke sent"), CodeRabbit on #534.
     */
    private fun moved(k: HaSignIn.Kept) = k.haBase != haBase()?.trim()?.trimEnd('/')

    private fun leftAtOldAddress() = event("Home Assistant's address changed, or another one is there now, so a Manage sign-in wasn't revoked at the old one. It stays under that person's profile in Home Assistant (Security, Refresh tokens) until removed there.")

    private val sweeper = if (sweepMs > 0) java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "gw-manage-sweep").apply { isDaemon = true } }
        .also { it.scheduleWithFixedDelay({ runCatching { sweep() } }, sweepMs, sweepMs, java.util.concurrent.TimeUnit.MILLISECONDS) }
    else null

    /**
     * The Manage page stops (the kiosk service stops its web server): the sweep stops with it, and every Home Assistant
     * sign-in it still keeps, usable or waiting for a retry, is ended in HA once more, off this thread, but one All panels
     * is using ([drain]). One HA doesn't take then stays under the person's profile (CodeRabbit on #534). A revoke still
     * under way, or a sign-in that finishes after, goes to the same last cleanup when it comes back.
     */
    fun stop() {
        stopping = true
        remote.close()
        if (clockMade.isInitialized()) clock.shutdownNow()
        sweeper?.shutdownNow()
        drain()
    }

    /**
     * Before the app's process ends: ends in Home Assistant what [stop] would, on this thread, as a background one's calls
     * would go with the process; then waits for an end that was under way already. The page itself goes on, with all it
     * does: the process may not end after all (a reboot Android refuses, a restart called off).
     */
    fun stopNow() {
        leaving = true
        try {
            drain { it() }
            val until = System.nanoTime() + END_WAIT_MS * 1_000_000
            while (ending.isNotEmpty() && System.nanoTime() < until) Thread.sleep(20)
        } finally {
            leaving = false
        }
    }

    /** Whether [stopNow] has anything to end in Home Assistant, or to wait for. */
    fun keepsAnySignIn(): Boolean = kept.isNotEmpty() || unrevoked.isNotEmpty() || ending.isNotEmpty()

    /**
     * Ends the kept sign-ins of sessions that have ended (run out, signed out elsewhere, HA's address changed), and those
     * whose own time is up ([KEEP_MS]). Runs every [sweepMs] on its own thread, so no request waits on Home Assistant's
     * revoke (CodeRabbit on #534).
     */
    fun sweep() {
        remote.sweep()
        monoMs().let { now -> flashes.values.removeAll { now >= it.untilMs } }
        sessions.dropExpired()
        dropEnded()
    }

    private fun dropEnded() {
        // Copies made by iterating: toList()'s one-item shortcut can call next() on a key another thread just took.
        // The retries are picked before the ends below: one that fails there is queued again for a later pass, not
        // tried twice more at once (CodeRabbit on #534).
        val due = unrevoked.keys.toCollection(ArrayList()).filterNot(::stillServes).map { it to (retryOrder[it] ?: 0L) }.sortedBy { it.second }.take(RETRIES_PER_SWEEP)
        // The candidates first, then the live sessions: one signed in meanwhile isn't a candidate (CodeRabbit on #534).
        // Read without pruning: list() would end the sessions of another address, perhaps one just made for a new one.
        val candidates = kept.keys.toCollection(ArrayList())
        val marked = leftFor + had
        if (candidates.isNotEmpty() || marked.isNotEmpty()) {
            val live = sessions.liveIds()
            // A "left at the old address" mark lasts as long as its session (CodeRabbit on #534).
            for (id in marked) if (id !in live) { leftFor.remove(id); had.remove(id) }
            val ha = haBase()?.trim()?.trimEnd('/')
            val now = monoMs()
            for (id in candidates) {
                val k = kept[id] ?: continue
                if (id !in live) endSession(id, now = true)
                else if (k.haBase != ha) endKept(id)
                else if (now >= k.untilMs) logEnded(k, endKept(id), "until its time was up")
            }
        }
        // Then the revokes HA didn't take, the longest-waiting first and a few per pass: an HA that doesn't answer can't
        // hold back the newly ended ones above for long. The rest wait for the next pass (CodeRabbit on #534).
        for ((id, order) in due) { endKept(id, order); if (!unrevoked.containsKey(id)) outgoing.remove(id) }
    }



    /**
     * The panel has another Home Assistant, which somebody chose. What the one before let in goes at once: its browsers, with
     * the sign-ins kept for them and its last yes about their people, and its apps. The sign-ins are ended at [endAt], where
     * that very Home Assistant was heard; with null, or for one from elsewhere, the token goes nowhere, as in [moved].
     * With [sameAddress], the address doesn't tell what's from which one: everything goes, and no token goes anywhere.
     */
    fun homeChanged(endAt: String?, sameAddress: Boolean = false) {
        // On disk too, and with them their last yes. A remembered browser's sign-in may be there alone, since a restart.
        val stored = sessions.endFor(haBase(), all = sameAddress)
        val live = sessions.liveIds()
        val old = endAt?.trim()?.trimEnd('/')
        val gone = ArrayList<Pair<String, HaSignIn.Kept>>()
        synchronized(grants) {
            for (from in listOf(kept, unrevoked)) for ((id, k) in from.entries.map { it.key to it.value }) if ((sameAddress || moved(k)) && from.remove(id, k)) {
                retryOrder.remove(id)
                outgoing.remove(id)
                ending.add(id) // a restart asked for meanwhile waits for them
                gone += id to k
            }
        }
        for (id in gone.map { it.first } + confirmed.keys.toCollection(ArrayList()) + asked.values.map { it.session } + leftFor + had) if (id !in live) endSession(id)
        if (sameAddress) { clients.revokeAll(); idempotency.clear() } else clients.syncHaBase(haBase())
        tokens.forget()
        pendingEnrollments.clear()
        oauth.clear()
        repeat((stored - gone.mapTo(HashSet()) { it.first }).size) { leftAtOldAddress() }
        if (gone.isNotEmpty()) background {
            for ((id, k) in gone) try {
                if (!sameAddress && k.haBase == old && runCatching { signIn.end(k) }.getOrDefault(false)) logEnded(k, Ended.DONE) else leftAtOldAddress()
            } finally { ending.remove(id) }
        }
    }

    /**
     * A factory reset (#33): signs every browser out, the one that asked for it too, and ends in Home Assistant the
     * sign-ins All panels kept for them. False when the sign-outs couldn't be saved: they hold until the app restarts.
     */
    fun signOutAll(): Boolean {
        val (ids, saved) = sessions.revokeAll()
        ids.forEach { endSession(it) }
        val (_, clientsSaved) = clients.revokeAll()
        pendingEnrollments.clear()
        oauth.clear()
        idempotency.clear()
        event("Every browser was signed out (factory reset)")
        return saved != SessionStore.Revoked.NOT_SAVED && clientsSaved != SessionStore.Revoked.NOT_SAVED
    }

    /** How many sessions are marked as having their sign-in left at an old address (tests). */
    fun leftMarks(): Int = leftFor.size

    /** Whether [session] has a Home Assistant sign-in kept for All panels (tests). */
    fun keepsHaSignIn(session: String): Boolean = kept.containsKey(session)

    /** How many questions wait for [session]'s answer (tests). */
    fun questionsWaiting(session: String): Int = asked.values.count { it.session == session }

    /**
     * Whether [token] answers the question about exactly this change for this session. Used up either way: a
     * replayed or a stale answer asks again. A form with `confirmed=1` and no token is no answer.
     */
    private fun answered(token: String?, session: String, section: String, key: String, value: String): Boolean =
        checkAnswer(token, session, section, key, value) == ManageApi.AnswerState.OK

    private fun checkAnswer(token: String?, session: String, section: String, key: String, value: String): ManageApi.AnswerState {
        if (token.isNullOrEmpty()) return ManageApi.AnswerState.MISSING
        val a = asked.remove(token) ?: return if (synchronized(expiredAsked) { token in expiredAsked }) {
            ManageApi.AnswerState.EXPIRED
        } else {
            ManageApi.AnswerState.MISMATCH
        }
        if (a.untilMs < monoMs()) {
            synchronized(expiredAsked) {
                expiredAsked += token
                while (expiredAsked.size > MAX_ASKED) expiredAsked.remove(expiredAsked.first())
            }
            return ManageApi.AnswerState.EXPIRED
        }
        return if (a == a.copy(session = session, section = section, key = key, value = value)) {
            ManageApi.AnswerState.OK
        } else {
            ManageApi.AnswerState.MISMATCH
        }
    }

    fun handle(req: HttpRequest): HttpResponse {
        // First, for the QR pages too: a page on another site whose name resolves here (DNS rebinding) mustn't start or
        // finish the panel's sign-in either. Every QR code names the panel by one of its own addresses.
        if (!hostAllowed(req.headers["host"], ownHosts())) return HttpResponse.text(400, manageText("manage.error.address"))
        if (req.method == "POST" && refusesShardPost(req.path) && !req.path.startsWith(ManageApi.PREFIX)) {
            return HttpResponse.text(403, manageText("manage.shards.unavailable"))
        }
        // Before setup and signed out too: it's the same on every panel.
        PageIcon.answer(req.method, req.path, scripts)?.let { return it }
        if (req.path in qrPaths) return qrPage(req)
        // Before setup, / is the QR sign-in, except for a browser already signed in to Manage (with the code).
        if (req.path == "/" && !setUp() && sessions.lookup(req.cookies[SESSION], haBase()) == null) return qrPage(req)
        // Called from a page on another panel, with a Home Assistant token rather than this page's cookie (#466).
        if (req.path.startsWith(ManageApi.PREFIX)) {
            HaTokenCheck.bearer(req.headers["authorization"])?.let { lent[SessionStore.hash(it)]?.atMs = monoMs() }
            return api.handle(req)
        }
        oauth.handle(req)?.let { return it }
        if (req.path == HANDOFF) return if (req.method == "POST") handoff(req) else HttpResponse.seeOther("/")
        if (req.path.startsWith(SCRIPTS)) return script(req.path.removePrefix(SCRIPTS))
        if (req.path == PageShell.FONT) return font()
        if (req.method != "GET" && req.method != "HEAD" && req.method != "POST") return HttpResponse.text(405, manageText("manage.error.notAllowed"))
        if (req.method == "POST" && !sameOrigin(req)) return HttpResponse.text(403, manageText("manage.error.form"))
        val session = sessions.lookup(req.cookies[SESSION], haBase())
        session?.let { takeOld(req, it) }
        if (req.bodyStream != null) return orSignIn(req, session) { if (req.path == ManageBackup.UPLOAD) backupUpload(req, session) else shardUpload(req, session) }
        // Back from the reload in signedOut() with the cookie: the same page, without the mark.
        // safeNext: a path on this panel only (`//host/` would leave it).
        if (session != null && req.method == "GET" && req.query[RELOADED] != null) return HttpResponse.seeOther(safeNext(withoutMark(req)))
        return when (req.path) {
            "/manage/ha" -> post(req) { startHa(req) }
            HaSignIn.CALLBACK -> haCallback(req)
            "/manage/code" -> if (req.method == "POST") codeSignIn(req) else codeDialog(req, null)
            "/manage/signout" -> post(req) { signOut(req, session) }
            else -> if (session == null) signedOut(req) else orSignIn(req, session) { signedIn(req, session) }
        }
    }

    /** Thrown where an action needs Home Assistant's word on this session's person and there's no sign-in left to ask with. */
    private class SignInFirst : RuntimeException()

    /** Thrown where Home Assistant says this session's person is no administrator: [why], for them. */
    private class NotAdministrator(val why: String) : RuntimeException()

    /**
     * [f]'s page, or Continue with Home Assistant when it needs that first ([SignInFirst]). The browser needn't sign out:
     * it comes back to the page it was on, with what it had typed there ([Draft]), and the new sign-in takes the session's
     * place. Someone who's no administrator any more is signed out ([NotAdministrator]).
     */
    private inline fun orSignIn(req: HttpRequest, s: Session?, f: () -> HttpResponse): HttpResponse = try {
        f()
    } catch (_: SignInFirst) {
        logEvent("Asked a browser to continue with Home Assistant before ${req.path}")
        val page = cameFrom(req)
        s?.let { x ->
            drafts.remove(x.id)
            Draft.of(req, page, x.user, monoMs() + DRAFT_MS)?.let { drafts[x.id] = it }
            // An upload goes back to its page, which asks.
            if (req.bodyStream != null) {
                drop(req)
                return backWith(x, Flash(page, signIn = true))
            }
        }
        signInPage(req, page, manageText("manage.auth.reverify"), 403, remember = s?.remember != false)
    } catch (e: NotAdministrator) {
        s?.let(::endNotAdministrator)
        signInPage(req, cameFrom(req), e.why, 403, cookies = listOf(clearCookie(SESSION)))
    }

    /** Home Assistant says [s]'s person is no administrator: this browser's session ends, with all it has. */
    private fun endNotAdministrator(s: Session) {
        logEvent("${who(s)} isn't a Home Assistant administrator any more: signed out (${s.browser})")
        if (sessions.revoke(s.id) == SessionStore.Revoked.NOT_SAVED) logEvent("That sign-out couldn't be saved; it holds until the app restarts")
        endSession(s.id)
    }

    /** The page whose form [req] is. */
    private fun cameFrom(req: HttpRequest): String = when {
        req.path.startsWith("/$SHARDS_PAGE/") -> "/$SHARDS_PAGE"
        req.path == ManageBackup.UPLOAD -> ManageBackup.PATH
        req.form["from"] == "mcp" -> "/$MCP_PAGE"
        req.path.startsWith("/${ManagePages.SECURITY}/") -> "/${ManagePages.SECURITY}"
        req.path == "/action/optimize" -> "/about"
        req.path == ManageOAuth.APPROVE -> "${ManageOAuth.APPROVE}?request=" + enc(req.form["request"] ?: req.query["request"].orEmpty())
        req.path == "/settings" -> req.form["section"].orEmpty().let { id ->
            val status = host.status()
            if (status.sections.any { it.id == id }) "/" + (status.panes.firstOrNull { it.sectionId == id }?.id ?: id) else "/"
        }
        else -> "/"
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
        if (req.method == "POST" && (req.path == HA_ACCESS || req.path == HA_FORGET || req.path == HA_KEEP || req.path in ManageRemote.ACTIONS)) return json(401, JSONObject().put("problem", MANAGE_ENDED).put("run", run))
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

    /** [remember]: how its box starts. [cookies]: what to set besides the browser's own id. */
    private fun signInPage(req: HttpRequest, next: String, problem: String?, status: Int = 200, remember: Boolean = true,
                           cookies: List<String> = emptyList()): HttpResponse {
        val ha = haBase()
        val haOk = ha != null && signIn.isLocal(ha)
        val set = cookies + listOfNotNull(preCookie(req)["Set-Cookie"])
        val why = problem ?: if (pin.homeMoved) manageText("manage.pin.homeMoved") else null
        return html(status, pages.signIn(name(), next, haOk, why, remember), formTargets = listOfNotNull(ha?.let(::origin)),
            extra = if (set.isEmpty()) emptyMap() else mapOf("Set-Cookie" to set.joinToString("\n")))
    }

    /** Whether Home Assistant answers the panel, which has to ask it who signed in. With its calls all busy it isn't asked: it does answer, then. */
    private fun answers(ha: String): Boolean {
        if (!haCalls.tryAcquire()) return true
        return try { signIn.gateway.answers(ha.trim().trimEnd('/')) } finally { haCalls.release() }
    }

    private fun startHa(req: HttpRequest): HttpResponse {
        val next = safeNext(req.form["next"])
        val ha = haBase() ?: return signInPage(req, next, manageText("manage.auth.useCode"), 409)
        val hostHeader = req.headers["host"]!!
        val s = sessions.lookup(req.cookies[SESSION], ha)
        // A page's own script asks for the address and goes there itself: Remote's Continue, and the Overview's.
        val script = req.form["go"] == "json"
        if (script && s == null) return json(401, JSONObject().put("problem", MANAGE_ENDED))
        if (script && s != null && !csrfOk(req, s)) return json(403, JSONObject().put("problem", manageText("manage.error.expired")))
        val remember = if (script) s?.remember == true else req.form["remember"] == "1"
        // Home Assistant's login page wouldn't load: say so here, where the panel's code is the other way in.
        if (signIn.isLocal(ha) && !answers(ha)) {
            logEvent("Home Assistant didn't answer, so a browser wasn't sent there to sign in")
            return if (script) json(503, JSONObject().put("problem", manageText("manage.panels.haUnavailable")))
            else signInPage(req, next, manageText("manage.auth.unreachable"), 503, remember)
        }
        val (pre, cookie) = pre(req)
        val (url, why) = signIn.start(ha, hostHeader.lowercase(), pre, remember, next, replaces = s?.id)
        if (script) return if (url == null) json(409, JSONObject().put("problem", why)) else json(200, JSONObject().put("url", url), cookie)
        if (url == null) return signInPage(req, next, why, 409, remember)
        return HttpResponse.seeOther(url, cookie)
    }

    private fun haCallback(req: HttpRequest): HttpResponse {
        val q = req.query
        return when (val r = signIn.finish(q["state"], q["code"], q["error"], req.cookies[PRE])) {
            is HaSignIn.Result.Failed -> {
                event("Sign-in through Home Assistant refused: ${r.title}")
                html(403, PageShell.qrPage(name(), r.title, PageShell.esc(r.text), PageShell.Look.PROBLEM,
                    button = """<a class="btn" href="/">${PageShell.esc(manageText("manage.auth.back"))}</a>"""))
            }
            is HaSignIn.Result.Ok -> {
                // Authenticated against the address the sign-in started with: if the panel's has changed since, start
                // again. Read once, so the session is bound to the address that was checked.
                val ha = haBase()
                if (r.haBase != ha?.trim()?.trimEnd('/')) {
                    // No session to keep it for: end it in HA. One HA didn't take waits for the sweep under its own id.
                    r.kept?.let { k -> if (!signIn.end(k)) retryLater("grant-" + ByteArray(12).also(random::nextBytes).joinToString("") { "%02x".format(it) }, k) }
                    return html(409, PageShell.qrPage(name(), manageText("manage.auth.moved"), PageShell.esc(manageText("manage.auth.signInAgain")), PageShell.Look.PROBLEM,
                        button = """<a class="btn" href="/">${PageShell.esc(manageText("manage.auth.back"))}</a>"""))
                }
                val (token, s) = sessions.create(r.user.name, SignedInWith.HOME_ASSISTANT, SessionStore.browserName(req.headers["user-agent"]), r.remember, ha)
                r.kept?.let { synchronized(grants) { keep(s.id, it) } }
                // Signed in again to go on ([orSignIn]): the browser's cookie is the new session's now, so the old one is over.
                r.replaces?.let { old ->
                    val before = sessions.find(old)
                    // The same person finds their form again, and an install that waited for them.
                    drafts.remove(old)?.takeIf { it.user == s.user }?.let { signedInDrafts[s.id] = it }
                    if (before != null && before.user == s.user) shards?.signedInAgain(old, s.id)
                    if (sessions.revoke(old) != SessionStore.Revoked.NONE) endSession(old)
                }
                // The page stopped while HA answered: no sweep will end this one.
                drainIfGoing()
                event("${r.user.name} signed in with Home Assistant (${s.browser})")
                // HA sent the browser here from another site: a redirect would still be cross-site, and the
                // new Strict cookie wouldn't go with it. A page that reloads to the target is same-site.
                html(200, PageShell.document(name(), "", """<meta http-equiv="refresh" content="0;url=${PageShell.esc(r.next)}">"""),
                    extra = mapOf("Set-Cookie" to sessionCookie(token, r.remember) + "\n" + clearCookie(PRE)))
            }
        }
    }

    /**
     * [HANDOFF], POST from a page on another panel (#466): `token` is the Home Assistant access token that page
     * holds. This panel asks its own Home Assistant who it belongs to ([HaTokenCheck]) and, for an administrator,
     * signs this browser in as a Home Assistant sign-in would, until the browser closes. The token is neither kept
     * nor revoked: it is the other page's. It comes from another site, so no Origin check; the token is the proof.
     */
    private fun handoff(req: HttpRequest): HttpResponse {
        fun refused(title: String, text: String, status: Int = 403, log: Boolean = true, extra: Map<String, String> = emptyMap()): HttpResponse {
            if (log) event("A sign-in from another panel's page was refused: $title")
            return html(status, PageShell.qrPage(name(), title, PageShell.esc(text), PageShell.Look.PROBLEM,
                button = """<a class="btn" href="/">${PageShell.esc(manageText("manage.auth.here"))}</a>"""), extra = extra)
        }
        // A fresh check asks Home Assistant every time: a page posting made-up tokens over and over (a cross-site form
        // can) would keep its few questions busy. So a few sign-ins per address at a time, then a pause (verifier on #487).
        if (!handoffs.allow(req.remote ?: "?", monoMs())) return refused(manageText("manage.auth.tooMany"), HANDOFF_PAUSE, 429, log = false,
            extra = mapOf("Retry-After" to (HANDOFF_WINDOW_MS / 1000).toString()))
        // Asked fresh: an answer kept from before must not start a 12-hour sign-in for a token revoked since.
        val ok = when (val r = tokens.check(req.form["token"], fresh = true)) {
            is HaTokenCheck.Result.Ok -> r
            is HaTokenCheck.Result.NotAdmin -> return refused(manageText("manage.auth.onlyAdmin"), manageText("manage.auth.notAdmin", "name" to r.name))
            HaTokenCheck.Result.NoHa -> return refused(manageText("manage.auth.unverified"), ManageApi.NO_HA)
            HaTokenCheck.Result.Refused, HaTokenCheck.Result.Gone -> return refused(manageText("manage.auth.error"), ManageApi.REFUSED)
            HaTokenCheck.Result.Busy -> return refused(manageText("manage.auth.wait"), ManageApi.BUSY)
        }
        // Bound to the address that confirmed the user, as haCallback binds its own: if it changed since, start again.
        val ha = haBase()
        if (ok.haBase != ha?.trim()?.trimEnd('/')) return refused(manageText("manage.auth.moved"), manageText("manage.auth.signInAgain"))
        val (token, s) = sessions.create(ok.user.name, SignedInWith.HOME_ASSISTANT, SessionStore.browserName(req.headers["user-agent"]), false, ha)
        event("${ok.user.name} signed in with Home Assistant from the Manage page on ${ManageApi.from(req, req.form["from"])} (${s.browser})")
        keepLongLived(req, s, ok.haBase, req.form["token"].orEmpty())
        // A page from another site posted here: a redirect would still be cross-site for the Strict cookie (see haCallback).
        val next = safeNext(req.form["next"])
        return html(200, PageShell.document(name(), "", """<meta http-equiv="refresh" content="0;url=${PageShell.esc(next)}">"""),
            extra = mapOf("Set-Cookie" to sessionCookie(token, false)))
    }

    /**
     * A handoff's session gets this panel's own Home Assistant sign-in, so All panels here needs no second login (2026-11-19
     * panel run): a long-lived token made with the handed access token, for a day (HA's shortest), named after this panel
     * and the browser so it reads plainly under the person's profile. Kept in memory with the session, for [KEEP_MS] at most,
     * and deleted in HA when it ends, like any kept sign-in. The sender's own sign-in is never handed over; panels still
     * don't trust each other. When HA
     * doesn't make one (or its calls are all busy), All panels here asks for Continue, as before.
     */
    private fun keepLongLived(req: HttpRequest, s: Session, ha: String, handed: String) {
        if (handed.isEmpty() || !haCalls.tryAcquire()) return
        val name = "Glassworks Manage on ${req.headers["host"] ?: "this panel"} (${s.browser}) " +
            ByteArray(2).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val made = try { signIn.gateway.createLongLived(ha, handed, name, LONG_LIVED_DAYS) } finally { haCalls.release() }
        if (made == null) { event("Home Assistant didn't make a sign-in for All panels here; it asks for one there"); return }
        keep(s.id, HaSignIn.Kept(ha, "", made, longLived = true), LONG_LIVED_USE_MS)
        // The page stopped meanwhile: no sweep will end this one.
        drainIfGoing()
    }

    /**
     * [HA_KEEP], POST from All panels on this panel (same origin, CSRF): the tab signed in to Home Assistant on its own
     * (Continue), and hands that sign-in's refresh token to this panel, which keeps it for the session as a Manage
     * sign-in with HA would be kept. The tab then drops its copy: one sign-in, used by every tab and every handoff of this
     * browser's session (2026-11-19 panel run). HA must renew it and name an administrator first.
     *
     * After an app restart the panel has forgotten the sign-in All panels was using, and that page may still hold an
     * `access` token from it, for `left` more seconds. It asks with `holds` whether the panel keeps one and which [run] this
     * is, and brings the token back after a new one. HA must name this person, still an administrator. The panel can't renew
     * it: it serves for what's left, and ends that sign-in in HA while HA still takes the token. The page says with which token it's
     * open (`here`) and, going away, that it's done with it (`away`), so a restart right after ends the sign-in ([letGo]).
     */
    private fun haKeep(req: HttpRequest, s: Session): HttpResponse {
        if (req.form["holds"] == "1") return json(200, JSONObject().put("kept", kept.containsKey(s.id)).put("run", run))
        req.form["here"]?.let { holds(it, s.id, pageOf(req)); return json(200, JSONObject().put("ok", true)) }
        req.form["away"]?.let { letGo(it, s.id, pageOf(req)); return json(200, JSONObject().put("ok", true)) }
        val access = req.form["access"].orEmpty()
        val refresh = req.form["refresh"].orEmpty().ifEmpty { access }
        if (refresh.isEmpty() || refresh.length > 4096) return json(400, JSONObject().put("problem", manageText("manage.auth.noLogin")))
        val ha = haBase()?.trim()?.trimEnd('/')?.takeIf { signIn.isLocal(it) } ?: return json(404, JSONObject().put("problem", ManageApi.NO_HA))
        // The same sign-in kept already (a second request with it) is plain success; another one means "revoke yours".
        val same = { k: HaSignIn.Kept? -> k != null && k.longLived == access.isNotEmpty() && k.refreshToken == refresh }
        // One in its last minutes makes way for a tab's own new one.
        val stays = { k: HaSignIn.Kept -> same(k) || access.isNotEmpty() || !closing(k) }
        kept[s.id]?.takeIf(stays)?.let { return json(200, JSONObject().put("ok", true).also { o -> if (!same(it)) o.put("already", true) }) }
        // An earlier sign-in of this session is still waiting for HA to confirm its revoke: one at a time, so that one
        // stays tracked until HA confirms it (CodeRabbit on #534). The tab keeps its own meanwhile.
        if (unrevoked.containsKey(s.id)) return json(409, JSONObject().put("problem", manageText("manage.auth.ending")))
        val host = req.headers["host"] ?: return json(400, JSONObject().put("problem", manageText("manage.auth.noLogin")))
        val clientId = "http://$host/"
        // Through [tokens], which knows one Home Assistant has turned away already.
        val owner = if (access.isEmpty()) null else when (val r = tokens.check(access, fresh = true)) {
            is HaTokenCheck.Result.Ok -> r.user.takeIf { r.haBase == ha } ?: return json(404, JSONObject().put("problem", ManageApi.NO_HA))
            is HaTokenCheck.Result.NotAdmin -> return json(403, JSONObject().put("problem", manageText("manage.auth.adminRequired")))
            HaTokenCheck.Result.Gone -> return json(403, JSONObject().put("problem", manageText("manage.auth.rejected")).put("refused", true))
            HaTokenCheck.Result.Refused -> return json(403, JSONObject().put("problem", manageText("manage.auth.adminRequired")))
            HaTokenCheck.Result.NoHa -> return json(404, JSONObject().put("problem", ManageApi.NO_HA))
            HaTokenCheck.Result.Busy -> return json(503, JSONObject().put("problem", BUSY))
        }
        if (!haCalls.tryAcquire()) return json(503, JSONObject().put("problem", BUSY))
        try {
            val t = if (owner != null) HaGateway.Tokens.Ok(access, null) else signIn.gateway.refresh(ha, clientId, refresh)
            if (t !is HaGateway.Tokens.Ok) return json(if ((t as HaGateway.Tokens.Failed).refused) 404 else 503,
                JSONObject().put("problem", if (t.refused) manageText("manage.auth.rejected") else manageText("manage.panels.haUnavailable")))
            val user = owner ?: signIn.gateway.currentUser(ha, t.accessToken)
            if (user?.isAdmin != true) return json(403, JSONObject().put("problem", manageText("manage.auth.adminRequired")))
            // One brought back is this person's own.
            if (access.isNotEmpty() && s.user != null && s.user != user.name) return json(403, JSONObject().put("problem", manageText("manage.auth.error")))
            // One step under the lock: a sign-out or a stop comes before all of it, or after and ends what's kept.
            synchronized(grants) {
                if (s.id !in sessions.liveIds()) return json(401, JSONObject().put("problem", MANAGE_ENDED))
                val k = if (access.isEmpty()) timed(HaSignIn.Kept(ha, clientId, refresh))
                    else {
                        val left = (req.form["left"]?.toLongOrNull() ?: 0).coerceIn(0, ACCESS_MS / 1000) * 1000
                        timed(HaSignIn.Kept(ha, clientId, lend(access, s.id, of = access, pageOf(req)), longLived = true), left - END_BEFORE_MS)
                    }
                // Another tab of this session kept its own first: this one isn't kept, so that tab revokes it (CodeRabbit on #534).
                kept[s.id]?.let { other ->
                    if (stays(other)) return json(200, JSONObject().put("ok", true).also { o -> if (!same(other)) o.put("already", true) })
                    val order = queued.incrementAndGet()
                    val key = "${s.id}~$order"
                    outgoing += key
                    unrevoked[key] = other
                    retryOrder[key] = order
                }
                had += s.id
                kept[s.id] = k
            }
            drainIfGoing()
            event("${user.name}'s Home Assistant sign-in from All panels is kept for this browser (${s.browser})")
            return json(200, JSONObject().put("ok", true))
        } finally {
            haCalls.release()
        }
    }

    /**
     * All panels (#466). Its script talks to this panel's Home Assistant and to the other panels' Manage
     * pages (any host, on [PORT]), and posts the handoff to them: the CSP allows those and nothing else.
     */
    private fun panels(status: PanelStatus, viewer: ManagePages.Viewer, session: String): HttpResponse {
        val local = haBase()?.trim()?.trimEnd('/')?.takeIf { signIn.isLocal(it) }
        // A CSP host-source can't be an IPv6 literal (CSP's host grammar has none), so the page couldn't reach it: say so
        // instead of offering a page that can't work (CodeRabbit on #488).
        val v6 = local != null && (runCatching { URI(local).host }.getOrNull()?.startsWith("[") == true)
        val ha = local?.takeIf { !v6 }
        // From the same read as the address the page gets: a kept sign-in counts only if it's for that address (CodeRabbit on #534).
        // One in its last minutes gives no more tokens: the page asks for a new one, which then takes its place.
        val haSignIn = ha != null && kept[session]?.let { it.haBase == ha && !closing(it) } == true
        val haOrigin = ha?.let(::origin)?.let { o -> " $o " + o.replaceFirst("http", "ws") }.orEmpty()
        val csp = "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; img-src 'self' data: blob:; font-src 'self'; base-uri 'none'; frame-ancestors 'none'; " +
            "connect-src 'self' http://*:$PORT$haOrigin; form-action 'self' http://*:$PORT"
        return HttpResponse.html(200, pages.panels(status, viewer, ha, session, if (v6) IPV6_HA else null, haSignIn, run), PageShell.securityHeaders() + mapOf("Content-Security-Policy" to csp))
    }

    /** The Overview. Its script, for the live screen, is there only for someone who may watch: any other time the page has none. */
    private fun overviewPage(status: PanelStatus, viewer: ManagePages.Viewer, req: HttpRequest, why: String?): HttpResponse {
        val screen = when {
            !viewer.homeAssistant || host.screen == null -> ManageOverview.Screen.DRAWN
            host.remoteControl.allowed -> ManageOverview.Screen.LIVE
            else -> ManageOverview.Screen.NOT_ALLOWED
        }
        val body = pages.overview(status, viewer, host.actions, notice(req.query["done"], why), host.update(), screen)
        return if (screen == ManageOverview.Screen.LIVE) HttpResponse.html(200, body, PageShell.securityHeaders() + mapOf("Content-Security-Policy" to REMOTE_CSP)) else html(200, body)
    }

    /** This panel's screen, and touching it ([ManageRemote]): a script of its own, which talks to this panel only. */
    private fun remotePage(status: PanelStatus, viewer: ManagePages.Viewer, s: Session): HttpResponse {
        val body = pages.remote(status, viewer, shown = host.screen != null, allowed = host.remoteControl.allowed, signIn = signInNeeded(s))
        return HttpResponse.html(200, body, PageShell.securityHeaders() + mapOf("Content-Security-Policy" to REMOTE_CSP))
    }

    /** Its calls: a Home Assistant administrator's only, a picture of the screen included, never the panel's code alone. */
    private fun remoteAction(req: HttpRequest, s: Session): HttpResponse {
        if (s.with != SignedInWith.HOME_ASSISTANT) return json(403, JSONObject().put("problem", manageText("manage.remote.admin")))
        // Stopping never waits for Home Assistant.
        if (req.path != ManageRemote.STOP) try {
            stillAdministrator(s, if (req.form[ManageRemote.WATCH] != null) CheckFor.REMOTE_WATCH else CheckFor.REMOTE_CONTROL)?.let { return json(403, JSONObject().put("problem", it)) }
        } catch (_: SignInFirst) {
            // Its page offers Continue right there ([startHa]'s `go`).
            return json(403, JSONObject().put("problem", manageText("manage.remote.again")).put("signIn", true))
        } catch (e: NotAdministrator) {
            endNotAdministrator(s)
            return json(401, JSONObject().put("problem", e.why), mapOf("Set-Cookie" to clearCookie(SESSION)))
        }
        val a = remote.handle(req, s.id, who(s))
        val json = a.json ?: return HttpResponse(a.status, mapOf("Content-Type" to a.type, "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff") + a.headers, a.bytes!!)
        return json(a.status, json)
    }

    /** What [stillAdministrator] checks for: Remote control bridges an HA outage briefly; live view and sensitive actions don't. */
    private enum class CheckFor { REMOTE_CONTROL, REMOTE_WATCH, ACTION }

    /** Re-verifies that a Home Assistant session still belongs to an administrator before a sensitive action. */
    internal fun checkAdministrator(s: Session): String? = stillAdministrator(s, CheckFor.ACTION)

    /** Panel codes are only required when [flag] is set and the browser signed in offline with the panel's code. */
    private fun needsCode(s: Session, flag: Boolean): Boolean = flag && s.with != SignedInWith.HOME_ASSISTANT

    /**
     * Whether Home Assistant still has [s]'s person as an administrator: null, or what to say. Asked with the sign-in kept
     * for the session, and again after [CONFIRM_MS]: a session lives for up to 30 days, longer than someone may stay one.
     * No sign-in kept (its time was up, Home Assistant ended it, or the app restarted): signing in again gives one, which
     * the page offers on the spot ([SignInFirst]). Home Assistant says no: the session ends ([NotAdministrator]).
     * [fresh]: no yes from before counts.
     * [check]: only [CheckFor.REMOTE_CONTROL] bridges an outage ([unsure]); [CheckFor.REMOTE_WATCH] and [CheckFor.ACTION]
     * require a fresh yes within [CONFIRM_MS].
     */
    private fun stillAdministrator(s: Session, check: CheckFor, fresh: Boolean = false): String? {
        val now = monoMs()
        val strict = check != CheckFor.REMOTE_CONTROL
        if (!fresh && lastYes(s)?.let { now < it.againAt && (!strict || now - it.atMs < CONFIRM_MS) } == true) return null
        fun again(): Nothing { noLonger(s); throw SignInFirst() }
        val k = kept[s.id]?.takeIf { !moved(it) && now < it.untilMs } ?: return again()
        if (!haCalls.tryAcquire()) return unsure(s, now, check)
        val before = refusals.get()
        val who = try {
            val access = if (k.longLived) k.refreshToken else when (val t = signIn.gateway.refresh(k.haBase, k.clientId, k.refreshToken)) {
                is HaGateway.Tokens.Ok -> t.accessToken
                is HaGateway.Tokens.Failed -> {
                    if (t.refused) dropRefused(s.id, k)
                    return if (t.refused || t.denied) again() else unsure(s, now, check)
                }
            }
            signIn.gateway.whoIs(k.haBase, access)
        } finally {
            haCalls.release()
        }
        return when (who) {
            WhoIs.NoAnswer -> unsure(s, now, check)
            WhoIs.Refused -> {
                // A token used as it is won't be taken the next time either, and each try counts as a failed sign-in there.
                if (k.longLived) dropRefused(s.id, k)
                again()
            }
            is WhoIs.Known -> if (who.user.isAdmin) {
                // A no that came while this yes was on its way is the newer answer, and so is a sign-out: this one isn't kept.
                synchronized(confirmed) {
                    if (refusals.get() == before && kept[s.id] === k) {
                        val againAt = minOf(now + CONFIRM_MS, k.untilMs)
                        confirmed[s.id] = Confirmed(now, againAt)
                        // For after an app restart, as old as makes it run out at the same moment.
                        boot()?.let { sessions.saidYes(s.id, Session.Yes(againAt - CONFIRM_MS, it)) }
                    }
                }
                null
            } else {
                noLonger(s)
                throw NotAdministrator(manageText("manage.auth.notAdmin", "name" to who.user.name))
            }
        }
    }

    /**
     * Home Assistant's last yes about [s]'s person. The app may have restarted since, as it does to start a shard: then it's
     * the one written down with a remembered browser's session, for the rest of its [CONFIRM_MS] and no longer. Not after the
     * panel itself started again: nothing says how long it was off.
     */
    private fun lastYes(s: Session): Confirmed? = synchronized(confirmed) {
        confirmed[s.id] ?: sessions.find(s.id)?.yes
            ?.takeIf { it.boot == boot() && monoMs() - it.atMs in 0 until CONFIRM_MS }
            ?.let { Confirmed(it.atMs, it.atMs + CONFIRM_MS) }
    }

    /** Whether the next thing that needs Home Assistant's word on [s]'s person asks for a sign-in first. */
    private fun signInNeeded(s: Session): Boolean {
        val now = monoMs()
        return s.with == SignedInWith.HOME_ASSISTANT && kept[s.id]?.let { !moved(it) && now < it.untilMs } != true && lastYes(s)?.let { now < it.againAt } != true
    }

    /**
     * Home Assistant unreachable, or its calls all busy, says nothing about the person: whoever is in control goes on, for
     * [OUTAGE_MS] after its last yes at most, and nobody new starts. One who watches, or runs a sensitive action, has none
     * of that time, and neither ends an ongoing control by asking.
     */
    private fun unsure(s: Session, now: Long, check: CheckFor): String? = synchronized(confirmed) {
        if (check == CheckFor.ACTION) return manageText("manage.remote.unsure")
        val watches = check == CheckFor.REMOTE_WATCH
        val last = confirmed[s.id]
        if (!watches && last != null && remote.holds(s.id) && now - last.atMs < OUTAGE_MS) {
            confirmed[s.id] = Confirmed(last.atMs, minOf(now + AGAIN_MS, last.atMs + OUTAGE_MS))
            return null
        }
        remote.end(s.id, if (watches) true else null)
        manageText("manage.remote.unsure")
    }

    /** Home Assistant said no: control ends, and another check still waiting for its answer can't extend it ([unsure]). */
    private fun noLonger(s: Session) = synchronized(confirmed) {
        refusals.incrementAndGet()
        forgetYes(s.id)
        remote.end(s.id)
    }

    /** The last yes about [session]'s person counts no more, after a restart neither. */
    private fun forgetYes(session: String) = synchronized(confirmed) {
        confirmed.remove(session)
        sessions.saidYes(session, null)
    }

    /** [ManagePages.PANELS_SCRIPT] and what it imports: GET, no session (they hold nothing but code). */
    private fun script(name: String): HttpResponse {
        val bytes = name.takeIf { it in SCRIPT_FILES }?.let(scripts) ?: return HttpResponse.text(404, manageText("manage.error.notFound"))
        return HttpResponse(200, mapOf("Content-Type" to "text/javascript; charset=utf-8", "Cache-Control" to "no-cache", "X-Content-Type-Options" to "nosniff"), bytes)
    }

    /** [PageShell.FONT]: no session, as the sign-in page is in Inter too. Its address changes with it, so browsers keep it. */
    private fun font(): HttpResponse {
        val bytes = scripts("inter.woff2") ?: return HttpResponse.text(404, manageText("manage.error.notFound"))
        return HttpResponse(200, mapOf("Content-Type" to "font/woff2", "Cache-Control" to "public,max-age=31536000,immutable", "X-Content-Type-Options" to "nosniff"), bytes)
    }

    /**
     * [HA_ACCESS], POST from All panels on this panel (same origin, CSRF): a fresh access token from the Home Assistant
     * sign-in kept with this session, so All panels needs no second sign-in (#466 panel run). A session signed in with
     * the panel's code has none: All panels asks for Continue with Home Assistant then. Never logged.
     */
    private fun haAccess(s: Session, page: String): HttpResponse {
        val k = kept[s.id] ?: return json(404, JSONObject().put("problem", manageText("manage.auth.notKept")).put("run", run))
        val movedNow = { moved(k) }
        // The page has the old address: it reloads to get the new one, rather than signing in at the old (CodeRabbit on #534).
        val addressChanged = { json(404, JSONObject().put("problem", ADDRESS_RELOAD).put("reload", true)) }
        if (movedNow()) { endKept(s.id); return addressChanged() }
        // A little before its time is up it's over: what All panels starts with a token has the time to finish ([LAST_MS]).
        val leftMs = k.untilMs - monoMs()
        // It isn't ended before its time: another tab was told its token is good until then. After it, here or by the sweep.
        if (leftMs <= LAST_MS) {
            if (leftMs <= 0) endKept(s.id)
            return json(404, JSONObject().put("problem", manageText("manage.auth.ended")))
        }
        if (k.longLived && tokens.gone(k.refreshToken, k.haBase)) {
            dropRefused(s.id, k)
            return json(404, JSONObject().put("problem", manageText("manage.auth.rejected")))
        }
        // One that's used as it is: a handoff's, or the access token All panels brought back.
        if (k.longLived) return json(200, JSONObject().put("access_token", lend(k.refreshToken, s.id, of = k.refreshToken, page)).put("expires_in", minOf(leftMs, ACCESS_MS) / 1000).put("run", run))
        // Home Assistant slow to answer mustn't take every worker: the Manage page's other requests still get one.
        if (!haCalls.tryAcquire()) return json(503, JSONObject().put("problem", BUSY))
        val t = try { signIn.gateway.refresh(k.haBase, k.clientId, k.refreshToken) } finally { haCalls.release() }
        // The Manage session ran out or was signed out while HA answered, whatever HA said: Sign in again, as for any
        // ended one; the sweep ends what it kept (CodeRabbit on #534).
        if (s.id !in sessions.liveIds()) return json(401, JSONObject().put("problem", MANAGE_ENDED))
        // The address changed while HA answered, whatever it said: reload for the new one (CodeRabbit on #534).
        if (movedNow()) { endKept(s.id); return addressChanged() }
        // All panels' Sign out, or HA's refusal, came meanwhile: no Try again for a sign-in that's over (CodeRabbit on #534).
        if (kept[s.id] !== k) return json(404, JSONObject().put("problem", manageText("manage.auth.ended")))
        return when (t) {
            is HaGateway.Tokens.Ok -> if (kept[s.id] !== k) {
                // All panels' Sign out, or HA's refusal, came meanwhile: no token for a sign-in that's over.
                json(404, JSONObject().put("problem", manageText("manage.auth.ended")))
            } else json(200, JSONObject().put("access_token", lend(t.accessToken, s.id, of = k.refreshToken, page)).put("expires_in", minOf(t.expiresIn, leftMs / 1000)).put("run", run))
            // HA refused it (revoked there, or run out): drop it, and All panels asks for a sign-in. Anything else (no
            // answer, a 5xx from HA or a proxy) is an outage: keep it, and All panels says so (CodeRabbit on #534).
            is HaGateway.Tokens.Failed -> if (t.refused) {
                dropRefused(s.id, k)
                json(404, JSONObject().put("problem", manageText("manage.auth.rejected")))
            } else json(503, JSONObject().put("problem",
                if (t.unreachable) manageText("manage.panels.haUnavailable") else manageText("manage.auth.refresh")))
        }
    }

    /**
     * [HA_FORGET], POST from All panels' Sign out (same origin, CSRF): ends in Home Assistant what's kept for this session, and
     * forgets its last yes whatever Home Assistant answers. After an app restart there may be nothing here while the page still
     * holds a token from before: `none`, with [run], so the page ends that one itself rather than take it for done.
     */
    private fun haForget(s: Session): HttpResponse {
        forgetYes(s.id)
        if (kept[s.id] == null && s.id !in had && s.id !in leftFor) {
            return json(404, JSONObject().put("problem", manageText("manage.auth.notKept")).put("none", true).put("run", run))
        }
        if (!haCalls.tryAcquire()) return json(503, JSONObject().put("problem", BUSY))
        val ended = try { val others = endOthersOf(s.id); endKept(s.id).let { if (others || it == Ended.LEFT) it else Ended.NOT_CONFIRMED } } finally { haCalls.release() }
        // Again: a yes that was asked for with it may have come in until it went.
        forgetYes(s.id)
        return when (ended) {
            Ended.DONE -> {
                event("${who(s)} ended the Home Assistant sign-in All panels used (${s.browser})")
                json(200, JSONObject().put("ok", true).put("run", run))
            }
            // Not revoked: the address moved, so the token didn't go to the old one. The page says how to remove it.
            Ended.LEFT -> json(200, JSONObject().put("ok", true).put("left", true))
            Ended.NOT_CONFIRMED -> json(502, JSONObject().put("problem", manageText("manage.auth.logout")))
        }
    }

    private fun json(status: Int, body: JSONObject, extra: Map<String, String> = emptyMap()) = HttpResponse(status,
        mapOf("Content-Type" to "application/json; charset=utf-8", "Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff") + extra,
        body.toString().toByteArray(Charsets.UTF_8))

    /** `/manage/code`, POST: show a code on the panel, or check the one typed. */
    private fun codeSignIn(req: HttpRequest): HttpResponse {
        val next = safeNext(req.form["next"])
        val remember = req.form["remember"] == "1"
        val (pre, cookie) = pre(req)
        req.form["pin"]?.let { return pinSignIn(req, pre, it, next, remember) }
        val typed = req.form["code"]
        if (typed == null) {
            pin.forget(pre)
            return when (val shown = code.show(PURPOSE_SIGN_IN, manageText("manage.code.purpose"), pre)) {
                is PanelCode.Show.Ok -> HttpResponse.seeOther(codePage(next, remember), cookie)
                is PanelCode.Show.Locked -> codeLocked(req, next, remember)
                is PanelCode.Show.Busy -> { capped(req, shown); codeDialog(req, busyText(shown), next, remember, 429) }
                PanelCode.Show.Unavailable -> {
                    event("The panel can't show a code (it may not draw over other apps)")
                    signInPage(req, next, if (haBase() != null) manageText("manage.code.instead") else NO_CODE, 503)
                }
            }
        }
        return when (val c = code.check(PURPOSE_SIGN_IN, pre, typed)) {
            // No session yet: someone at the panel can read its code without knowing the PIN.
            PanelCode.Check.Ok -> if (pin.isSet) {
                pin.codeGiven(pre)
                HttpResponse.seeOther(codePage(next, remember), cookie)
            } else signedInWithCode(req, next, remember, null)
            is PanelCode.Check.Wrong -> {
                event("Wrong code typed to sign in")
                codeDialog(req, if (c.triesLeft > 0) manageText("manage.code.wrong", "count" to c.triesLeft)
                    else manageText("manage.code.last"), next, remember, 401)
            }
            PanelCode.Check.NoCode -> codeDialog(req, manageText("manage.code.expired"), next, remember, 401)
            is PanelCode.Check.Locked -> codeLocked(req, next, remember)
        }
    }

    private fun codePage(next: String, remember: Boolean) = "/manage/code?next=" + enc(next) + if (remember) "&remember=1" else ""

    /** [gave]: the PIN set when it was checked. One set since ends this session at its next request ([SessionStore]). */
    private fun signedInWithCode(req: HttpRequest, next: String, remember: Boolean, gave: String?): HttpResponse {
        val before = sessions.lookup(req.cookies[SESSION], haBase())
        val (token, s) = sessions.create(null, SignedInWith.PANEL_CODE, SessionStore.browserName(req.headers["user-agent"]), remember, haBase(), gave)
        // Signed in with Home Assistant until now, and it's down: the cookie is the new session's, so the old one is over.
        if (before != null && sessions.revoke(before.id) != SessionStore.Revoked.NONE) endSession(before.id)
        event("A browser signed in with the panel's code${if (gave != null) " and the PIN" else ""} (${s.browser})")
        return HttpResponse.seeOther(next, mapOf("Set-Cookie" to sessionCookie(token, remember) + "\n" + clearCookie(PRE)))
    }

    /** The PIN after the code: only for the browser that just gave the right code ([ManagePin.codeGiven]). */
    private fun pinSignIn(req: HttpRequest, browser: String, typed: String, next: String, remember: Boolean): HttpResponse {
        if (!pin.expects(browser)) return codeDialog(req, manageText("manage.code.expired"), next, remember, 401)
        val now = pin.id
        val problem = pin.check(typed) ?: return if (pin.forget(browser)) signedInWithCode(req, next, remember, now)
            else codeDialog(req, manageText("manage.code.expired"), next, remember, 401)
        return pinDialog(problem, next, remember, if (pin.waiting) 429 else 401)
    }

    private fun pinDialog(problem: String?, next: String, remember: Boolean, status: Int) =
        html(status, pages.pinDialog(name(), mapOf("next" to next) + if (remember) mapOf("remember" to "1") else emptyMap(), problem, pin.homeMoved))

    /** The PIN's dialog on the Security page ([SettingsItem.SignIn.digits]): a new one twice, or Turn off. */
    private fun changePin(req: HttpRequest, s: Session, viewer: ManagePages.Viewer, page: String, key: String): HttpResponse {
        if (s.with == SignedInWith.HOME_ASSISTANT) {
            stillAdministrator(s, CheckFor.ACTION)?.let { problem ->
                logEvent("${who(s)} couldn't change Settings PIN: $problem")
                return settingsPage(host.status(), viewer, page.removePrefix("/"), ManagePages.Dialog.Edit(key, problem), code = 403, mine = s.id)!!
            }
        }
        val problem = pin.change(req.form, who(s), homeAssistant = s.with == SignedInWith.HOME_ASSISTANT)
            ?: run { sessions.gavePin(s.id, pin.id); return HttpResponse.seeOther(page) }
        return settingsPage(host.status(), viewer, page.removePrefix("/"), ManagePages.Dialog.Edit(key, problem), code = 422, mine = s.id)!!
    }

    private fun codeLocked(req: HttpRequest, next: String, remember: Boolean) =
        codeDialog(req, manageText("manage.code.locked", "time" to hhmm(code.lockedUntil() ?: 0)), next, remember, 429)

    private fun codeDialog(req: HttpRequest, problem: String?, next: String = safeNext(req.query["next"]),
                           remember: Boolean = req.query["remember"] == "1", status: Int = 200): HttpResponse {
        if (req.method == "GET" && req.cookies[PRE]?.let(pin::expects) == true) return pinDialog(pin.waitLine(), next, remember, 200)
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
        val viewer = ManagePages.Viewer(who(s), s.csrf, homeAssistant = s.with == SignedInWith.HOME_ASSISTANT, host = req.headers["host"].orEmpty())
        if (req.method == "POST") {
            if (!csrfOk(req, s)) return HttpResponse.text(403, manageText("manage.error.expired"))
            return posted(req, s, viewer)
        }
        signedInDrafts[s.id]?.takeIf { it.isFor(req) && signedInDrafts.remove(s.id, it) && monoMs() < it.untilMs }?.let { d -> again(req, s, viewer, d)?.let { return it } }
        val status = host.status()
        val path = req.path
        val flash = shownOnce(req, s)
        if (flash?.signIn == true) return signInPage(req, path, manageText("manage.auth.reverify"), 403, remember = s.remember)
        // Opening Manage checks the links of shards installed from one, in the background and at most hourly.
        if (path == "/" || path == "/$SHARDS_PAGE") shards?.checkUpdates()
        return when {
            path == "/" -> overviewPage(status, viewer, req, flash?.problem)
            path == "/log" -> {
                val level = when (req.query["level"]) { "warning" -> LogEntry.Level.WARNING; "error" -> LogEntry.Level.ERROR; else -> LogEntry.Level.INFO }
                val q = req.query["q"].orEmpty().take(100)
                html(200, pages.log(status, viewer, log.read(level, q), level, q))
            }
            path == "/log/diagnostics.txt" -> diagnostics()
            path == "/security" && req.query["edit"] == null -> securityResponse(200, status, viewer, s.id, notice(req.query["done"]), req.query["usb"], req.query["net"], newToken = flash?.token)
            path == "/about" -> html(200, pages.about(status, viewer, host.optimization(), req.query[ManagePages.LIVE_PARAM] == "off"))
            path == ManageBackup.PATH -> backup.page(req, s.id, viewer, flash?.problem)
            path == ManageBackup.DOWNLOAD -> backup.download(who(s))
            path == ManagePages.PANELS -> panels(status, viewer, s.id)
            path == ManageRemote.PATH -> remotePage(status, viewer, s)
            path == ManageOAuth.APPROVE -> oauthPage(req, s, viewer)
            path == "/confirm/reboot" -> html(200, rebootDialog(status, viewer, null))
            else -> {
                val edit = req.query["edit"]?.let { ManagePages.Dialog.Edit(it) }
                if (ManagePages.LIVE_PARAM !in req.query) status.sections.firstOrNull { it.id == path.removePrefix("/") }?.let { runCatching { it.opened() } }
                settingsPage(status, viewer, path.removePrefix("/"), dialog = edit, problem = flash?.problem, done = req.query["done"], newToken = flash?.token,
                    paused = req.query[ManagePages.LIVE_PARAM] == "off", mine = s.id, query = req.query)
                    ?: html(404, pages.notFound(status, viewer))
            }
        }
    }

    /**
     * The page [d]'s form was on, with what was typed in it, now that its browser has signed in again: the question again, or
     * the sheet, filled in but for its secrets. Sending it is the person's, and asks everything it asked before. Null when
     * there's nothing (left) to fill in: the page as it is.
     */
    private fun again(req: HttpRequest, s: Session, viewer: ManagePages.Viewer, d: Draft): HttpResponse? {
        val v = d.values
        val status = host.status()
        return when (d.path) {
            "/action/reboot" -> if (!host.actions.canReboot) null
                else html(200, rebootConfirmDialog(status, viewer, ask(s.id, "overview", "reboot", SettingsItem.Action.RUN)))
            "/security/clients/create" -> if (req.path == "/$MCP_PAGE") settingsPage(status, viewer, MCP_PAGE, mine = s.id, typed = v)
                else securityResponse(200, status, viewer, s.id, null, typed = v)
            ManageOAuth.APPROVE -> oauthPage(req, s, viewer, ticked = v.keys)
            Draft.SHARD_LINK -> settingsPage(status, viewer, SHARDS_PAGE, mine = s.id, typed = mapOf(ManageExtensions.LINK to v["url"].orEmpty()))
            Draft.SHARD_CATALOG -> settingsPage(status, viewer, SHARDS_PAGE, mine = s.id, typed = mapOf(ManageExtensions.CATALOG to v["url"].orEmpty()))
            else -> {
                val id = v["section"].orEmpty()
                val key = v["key"].orEmpty()
                val dialog = when (val item = status.sections.firstOrNull { it.id == id }?.let { ManageApi.find(it, key) }) {
                    is SettingsItem.Action -> ManageApi.question(item, SettingsItem.Action.RUN)?.let { q ->
                        ManagePages.Dialog.Confirm(key, SettingsItem.Action.RUN, q, ask(s.id, id, key, SettingsItem.Action.RUN))
                    }
                    is SettingsItem.Wifi -> if (!runCatching { item.open() }.getOrDefault(false)) null
                        else ManagePages.Dialog.Wifi(key, ask(s.id, id, key, WIFI_JOIN), code = false, typed = v["network"]?.takeIf { it.isNotBlank() } ?: v["pick"])
                    is SettingsItem.SignIn -> ManagePages.Dialog.Edit(key, typed = v["user"])
                    else -> null
                } ?: return null
                settingsPage(status, viewer, req.path.removePrefix("/"), dialog, mine = s.id)
            }
        }
    }

    /** The Security page: the signed-in browsers ([mine] is this one's), the core's Security section, and this frame's cards. */
    private fun securityResponse(code: Int, status: PanelStatus, viewer: ManagePages.Viewer, mine: String, notice: ManagePages.Notice?,
                                 usbQuery: String? = null, netQuery: String? = null, dialog: ManagePages.Dialog? = null,
                                 problem: String? = null, newToken: String? = null, typed: Map<String, String> = emptyMap(),
                                 tokenProblem: String? = null): HttpResponse {
        val body = pages.security(
            status, viewer, sessions.list(haBase()), mine, notice,
            more = usb?.cards(viewer, usbQuery, netQuery).orEmpty(), dialog = dialog, problem = problem,
            clients = clients.list(haBase()),
            pendingClients = pendingEnrollments.pending(), newToken = newToken, typed = typed, tokenProblem = tokenProblem,
        )
        if (usb == null && newToken == null) return html(code, body)
        return HttpResponse.html(code, body.inPanelLanguage(), PageShell.securityHeaders() + mapOf("Content-Security-Policy" to SECURITY_CSP))
    }

    /**
     * A pane's or a core section's page by [id], or null when the panel has no such page. The core's Security section
     * draws on the Security page, with the signed-in browsers; [mine] is the session that asks.
     */
    private fun settingsPage(status: PanelStatus, viewer: ManagePages.Viewer, id: String, dialog: ManagePages.Dialog? = null,
                             problem: String? = null, done: String? = null, code: Int = 200, problemSee: String? = null, paused: Boolean = false,
                             mine: String = "", query: Map<String, String> = emptyMap(), newToken: String? = null,
                             typed: Map<String, String> = emptyMap(), tokenProblem: String? = null): HttpResponse? {
        val pane = status.panes.firstOrNull { it.id == id }
        val section = status.sections.firstOrNull { it.id == (pane?.sectionId ?: id) }
        if (pane == null && section == null) return null
        // An edit link for an item the page doesn't have now, or one changed in its row (a switch, a slider), is the page itself.
        val shown = dialog?.takeIf { d ->
            val item = section?.let { ManageApi.find(it, d.key) }
            d is ManagePages.Dialog.Confirm || (item != null && item !is SettingsItem.Switch && item !is SettingsItem.Slider && item !is SettingsItem.Action)
        }
        if (pane == null && id == ManagePages.SECURITY) return securityResponse(code, status, viewer, mine, sectionNotice(done), dialog = shown, problem = problem, newToken = newToken)
        // The Shards page: its install screen or Install a shard after the list, which the panel shows too.
        val shardsPage = id == SHARDS_PAGE && section != null
        val content = if (shardsPage) shards?.content(mine, viewer, query, typed) else null
        val more = if (id == MCP_PAGE) addToHomeAssistant(viewer) + (if (viewer.homeAssistant) pages.createToken(viewer, mcpOnly = true, typed = typed, problem = tokenProblem) else "") else ""
        val made = if (id == MCP_PAGE) newToken?.let(pages::madeToken).orEmpty() else ""
        val body = pages.section(status, viewer, "/$id", pane?.title ?: section!!.title, pane?.state, section, pane?.links.orEmpty(),
            dialog = shown, problem = problem, restart = done == "restart", notice = sectionNotice(done), problemSee = problemSee, paused = paused, lead = content?.lead.orEmpty() + made, cards = content?.cards.orEmpty() + more)
        return if (made.isEmpty()) html(code, body) else html(code, body, extra = mapOf("Content-Security-Policy" to SECURITY_CSP))
    }

    /** What Home Assistant's own MCP integration asks for, under the MCP Server shard's settings. */
    private fun addToHomeAssistant(viewer: ManagePages.Viewer): String {
        val port = mcpPort() ?: return ""
        val ips = ownHosts().filter { h -> h.count { it == '.' } == 3 && h.all { it.isDigit() || it == '.' } && !ManageApi.isLoopbackAddress(h) && !h.startsWith("169.254.") }
        // The one this browser uses is known to work, on a panel with a hotspot or a cable too.
        val ip = viewer.host.substringBefore(':').takeIf { it in ips } ?: ips.firstOrNull() ?: return ""
        // The secret goes to a Home Assistant administrator's page only.
        val secret = if (viewer.homeAssistant) oauth.homeAssistantSecret() ?: return "" else null
        return pages.addToHomeAssistant("http://" + ip + ":" + port + ManageOAuth.MCP_PATH, ManageOAuth.HOME_ASSISTANT, secret)
    }

    // ------------------------------------------------------------------ an MCP client's sign-in

    /** Who asks to connect, and what for: an administrator ticks what it may do. */
    private fun oauthPage(req: HttpRequest, s: Session, viewer: ManagePages.Viewer, problem: String? = null, status: Int = 200,
                          ticked: Set<String>? = null): HttpResponse {
        val ask = oauth.waiting(req.query["request"] ?: req.form["request"])
            ?: return html(404, PageShell.qrPage(name(), manageText("manage.oauth.problem"), PageShell.esc(manageText("manage.oauth.expired")), PageShell.Look.PROBLEM))
        // The panel's code alone can't let an app in: Home Assistant says who's an administrator.
        if (s.with != SignedInWith.HOME_ASSISTANT) return signInPage(req, cameFrom(req), manageText("manage.security.clientAdminApprove"), 403)
        return html(status, pages.oauth(name(), viewer, ask, problem, ticked))
    }

    /**
     * Create a token, on the MCP Server's page or on Security, which then shows it once ([Flash]): it's never in an address or
     * the Log. One that's refused keeps what was typed, and says why in its form.
     */
    private fun createToken(req: HttpRequest, s: Session, viewer: ManagePages.Viewer): HttpResponse {
        val onMcp = req.form["from"] == "mcp" && host.status().let { st -> st.sections.any { it.id == MCP_PAGE } || st.panes.any { it.id == MCP_PAGE } }
        fun refused(status: Int, why: String): HttpResponse {
            // Without Home Assistant there's no form here to say it in.
            val (top, inForm) = if (viewer.homeAssistant) null to why else why to null
            val typed = req.form.filterKeys { it == "name" || it == "service" || it.startsWith("scope.") }
            return (if (onMcp) settingsPage(host.status(), viewer, MCP_PAGE, problem = top, code = status, mine = s.id, typed = typed, tokenProblem = inForm) else null)
                ?: securityResponse(status, host.status(), viewer, s.id, null, problem = top, typed = typed, tokenProblem = inForm)
        }
        if (s.with != SignedInWith.HOME_ASSISTANT) return refused(403, manageText("manage.action.admin"))
        val name = ClientStore.sanitizeName(req.form["name"]) ?: return refused(422, manageText("manage.token.noName"))
        val scopes = ManageScope.entries.filter { req.form["scope." + it.wire] == "1" }.toSet()
        if (scopes.isEmpty()) return refused(422, manageText("manage.oauth.none"))
        val service = req.form["service"]?.takeIf { it == ManageApi.MCP_SERVICE || it == ClientStore.DEFAULT_SERVICE } ?: return refused(422, manageText("manage.api.invalidRequest"))
        val (ha, denied) = freshAdministrator(s)
        if (denied != null) return refused(403, denied)
        val (token, client) = clients.createOrNull(name, scopes, who(s), ha, service = service) ?: return refused(500, manageText("manage.auth.temporary"))
        logClients("${who(s)} created a token for ${client.name} (${client.id}, $service, scopes: ${scopes.map { it.wire }.sorted().joinToString(", ")})")
        return backWith(s, Flash(if (onMcp) "/$MCP_PAGE" else "/${ManagePages.SECURITY}", token = token))
    }

    private fun oauthAnswer(req: HttpRequest, s: Session, viewer: ManagePages.Viewer): HttpResponse {
        val id = req.form["request"].orEmpty()
        val ask = oauth.waiting(id) ?: return oauthPage(req, s, viewer)
        if (req.form["answer"] != "connect") {
            val to = oauth.deny(id)?.second ?: return oauthPage(req, s, viewer)
            logClients("${who(s)} didn't let ${ask.app.name} connect to the MCP server")
            return html(200, pages.oauthDone(name(), ask, to, connected = false))
        }
        if (s.with != SignedInWith.HOME_ASSISTANT) return oauthPage(req, s, viewer)
        val scopes = ask.scopes.filter { req.form["scope." + it.wire] == "1" }.toSet()
        if (scopes.isEmpty()) return oauthPage(req, s, viewer, manageText("manage.oauth.none"), 422)
        val (ha, denied) = freshAdministrator(s)
        if (denied != null) {
            logClients(ManageUsbDebugging.refusedWithoutHa(who(s), "connect an MCP client"))
            return oauthPage(req, s, viewer, denied, 403)
        }
        val to = oauth.approve(id, scopes, who(s), ha) ?: return oauthPage(req, s, viewer)
        return html(200, pages.oauthDone(name(), ask, to, connected = true))
    }

    /** The Home Assistant address that says right now that [s]'s person is an administrator, or why it doesn't. */
    private fun freshAdministrator(s: Session): Pair<String?, String?> {
        val checked = kept[s.id]?.haBase
        val denied = stillAdministrator(s, CheckFor.ACTION, fresh = true)
        if (denied != null) return null to denied
        return if (checked == null || haBase()?.trim()?.trimEnd('/') != checked) null to manageText("manage.api.changed") else checked to null
    }

    private fun sectionNotice(done: String?): ManagePages.Notice? = when (done) {
        "gone" -> ManagePages.Notice(manageText("manage.change.gone"), ManagePages.Notice.Tone.FAILED)
        "pending" -> ManagePages.Notice(manageText("manage.change.pending"), ManagePages.Notice.Tone.WORKING)
        "installed" -> ManagePages.Notice(manageText("manage.shards.installed"))
        "updated" -> ManagePages.Notice(manageText("manage.shards.updated"))
        "catalogRefreshed" -> ManagePages.Notice(manageText("manage.shards.catalog.refreshed"))
        "catalogAdded" -> ManagePages.Notice(manageText("manage.shards.catalog.added"))
        "catalogRemoved" -> ManagePages.Notice(manageText("manage.shards.catalog.removed"))
        DONE_WIFI -> ManagePages.Notice(dev.glassworks.settings.WifiSettings.SWITCHING)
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
        if (item is SettingsItem.Wifi) return changeWifi(req, s, viewer, id, page, key, what, item)
        // An action only a Home Assistant administrator may run here (removing a shard): never for the panel's code alone.
        if (item is SettingsItem.Action && item.needsHomeAssistant && s.with != SignedInWith.HOME_ASSISTANT) {
            event(ManageUsbDebugging.refusedWithoutHa(who(s), "run $what"))
            return settingsPage(status, viewer, page.removePrefix("/"), problem = manageText("manage.action.admin"), code = 403, mine = s.id)!!
        }
        // The time window's dialog sends On, From and To; the rest send their value as text. Trimmed here, as
        // SettingsChange.change trims it, so a padded value (" run ") can't skip the question (CodeRabbit on #331).
        val raw = (if (item is SettingsItem.TimeRange) (if (req.form["on"] == "1") "${req.form["from"].orEmpty()}-${req.form["to"].orEmpty()}" else "")
            else req.form["value"].orEmpty()).trim()
        // High-impact actions skip the panel code for HA admins, so re-verify the 30-day session against Home Assistant.
        if (item is SettingsItem.Action && (item.needsCode || item.needsHomeAssistant) && raw == SettingsItem.Action.RUN && s.with == SignedInWith.HOME_ASSISTANT) {
            stillAdministrator(s, CheckFor.ACTION)?.let { problem ->
                logEvent("${who(s)} couldn't run $what: $problem")
                return settingsPage(status, viewer, page.removePrefix("/"), problem = problem, code = 403, mine = s.id)!!
            }
        }
        // A change that asks first on the panel asks here too, and runs only with the answer to that question:
        // a one-shot token the dialog carries, for this session and this exact change (#269 verifier).
        val question = ManageApi.question(item, raw)
        val fromOverview = req.form[ManagePages.FROM] == ManagePages.FROM_OVERVIEW
        val atPanel = item is SettingsItem.Action && needsCode(s, item.needsCode) && raw == SettingsItem.Action.RUN
        val confirmed = (question != null || atPanel) && answered(req.form["answer"], s.id, id, key, raw)
        if (question != null && !confirmed) {
            return settingsPage(status, viewer, page.removePrefix("/"), ManagePages.Dialog.Confirm(key, raw, question, ask(s.id, id, key, raw), from = ManagePages.FROM_OVERVIEW.takeIf { fromOverview }), mine = s.id)!!
        }
        // Then, for an offline code session on an action that needs someone at the panel, the code it shows.
        if (atPanel) codeGate(req, s, viewer, id, key, page, item as SettingsItem.Action, confirmed)?.let { return it }
        // − and + say which way, never a value: where that leads is read on the panel, where it's then set.
        val step = req.form[ManageStage.STEP]?.takeIf { item is SettingsItem.Slider && "value" !in req.form }
        val problem = if (step == null) apply(item, raw) else onMain { done ->
            // On the panel's main thread: a value that can't be read is an answer, as a save that throws is.
            val to = runCatching { ManageStage.stepped(item as SettingsItem.Slider, step) }.getOrNull()
            if (to == null) done(SettingsChange.CANT_NOW) else SettingsChange.change(item, to, done)
        }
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
        if (problem == null) return HttpResponse.seeOther(when {
            SettingsChange.restarts(item) -> "$page?done=restart"
            // A pane's switch on the Overview: back to it there, unless it leaves something to choose on its page (the radio's role).
            fromOverview -> host.status().sections.firstOrNull { it.id == id }?.master?.see?.let { "$page#${pages.anchor(it)}" } ?: ManagePages.TO_PANES
            // Turned up step by step: the page opens where the keyboard was.
            item is SettingsItem.Slider -> "$page#${pages.anchor(key)}"
            else -> page
        })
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
        // A saved network's row is titled with its name: say what the code is for instead.
        val forget = section == CoreSettings.NETWORK && WifiSettings.isForget(key)
        val title = if (forget) WifiSettings.FORGETTING else item.title
        fun dialog(problem: String?, status: Int) = html(status, actionCodeDialog(viewer, s, section, key, page, item, title, problem))
        val typed = req.form["code"]
        if (typed == null || !confirmed) return when (val shown = code.show(purpose, if (forget) WifiSettings.FORGET_CODE else title, s.id)) {
            is PanelCode.Show.Ok -> dialog(null, 200)
            is PanelCode.Show.Locked -> dialog(lockedText(), 429)
            is PanelCode.Show.Busy -> { capped(req, shown); dialog(busyText(shown), 429) }
            PanelCode.Show.Unavailable -> {
                event("${who(s)}: $what refused, the panel can't show a code")
                settingsPage(host.status(), viewer, page.removePrefix("/"), problem = manageText("manage.code.required", "title" to title), code = 503, mine = s.id)!!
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
                                 item: SettingsItem.Action, title: String, problem: String?): String {
        val run = SettingsItem.Action.RUN
        val status = host.status()
        val behind = settingsPage(status, viewer, page.removePrefix("/"), mine = s.id)?.body?.toString(Charsets.UTF_8).orEmpty()
        return pages.codeDialog(pages.tab(status), manageText("manage.code.enter"), manageText("manage.code.action", "title" to title),
            "/settings", item.confirm?.action ?: item.label, page,
            mapOf("csrf" to viewer.csrf, "section" to section, "key" to key, "value" to run, "answer" to ask(s.id, section, key, run)), problem,
            // An action that asks first costs something (the reset): its button has a rose dot, as Reboot's.
            danger = item.confirm != null,
            behindHtml = behind.substringAfter("<body>").substringBeforeLast("</body>"))
    }

    /**
     * The Wi-Fi row (#660). Change opens the sheet and, for an item that [SettingsItem.Wifi.needsCode], shows the panel's
     * code for this browser at the same time; Join sends the network, its password, the code and the sheet's one-shot
     * answer. The name's checks come before the code's, so a typo doesn't use the code up; the change starts only with
     * the right code. The password goes to the item's join and nowhere else: not to the Log, not back into the sheet.
     * Started, the page says the panel is switching ([WifiSettings.SWITCHING][dev.glassworks.settings.WifiSettings]).
     */
    private fun changeWifi(req: HttpRequest, s: Session, viewer: ManagePages.Viewer, section: String, page: String,
                           key: String, what: String, item: SettingsItem.Wifi): HttpResponse {
        val purpose = "$PURPOSE_ACTION:$section/$key"
        val askCode = needsCode(s, item.needsCode)
        // The sheet's own fields say it was sent: with nothing nearby there is no `pick`, and a blank name is a mistake to
        // point out, not the row's Change again (which would replace the code just typed).
        val sent = "network" in req.form || "pick" in req.form
        val network = req.form["network"]?.takeIf { it.isNotBlank() } ?: req.form["pick"].orEmpty()
        fun sheet(problem: String?, status: Int) = settingsPage(host.status(), viewer, page.removePrefix("/"),
            ManagePages.Dialog.Wifi(key, ask(s.id, section, key, WIFI_JOIN), askCode, problem, network), code = status, mine = s.id)!!
        fun refused(problem: String, status: Int) = settingsPage(host.status(), viewer, page.removePrefix("/"), problem = problem, code = status, mine = s.id)!!
        if (s.with == SignedInWith.HOME_ASSISTANT) {
            stillAdministrator(s, CheckFor.ACTION)?.let { problem ->
                logWifi("${who(s)} couldn't start a Wi-Fi change: $problem")
                return refused(problem, 403)
            }
        }
        /** A code for this browser and the sheet with it, or why not. */
        fun withCode(problem: String?, status: Int): HttpResponse {
            if (!askCode) return sheet(problem, status)
            return when (val shown = code.show(purpose, manageText("manage.wifi.codeFor"), s.id)) {
                is PanelCode.Show.Ok -> sheet(problem, status)
                is PanelCode.Show.Locked -> sheet(lockedText(), 429)
                is PanelCode.Show.Busy -> { capped(req, shown); sheet(busyText(shown), 429) }
                PanelCode.Show.Unavailable -> {
                    logWifi("${who(s)}: $what refused, the panel can't show a code")
                    refused(manageText("manage.wifi.noCode"), 503)
                }
            }
        }
        if (!runCatching { item.open() }.getOrDefault(false)) return refused(SettingsChange.WIFI_BUSY, 409)
        // Change on the row (no network yet), or a stale answer: the sheet, with the panel's code for offline sessions.
        if (!sent || !answered(req.form["answer"], s.id, section, key, WIFI_JOIN)) return withCode(null, 200)
        SettingsChange.wifiProblem(item, network, req.form["password"].orEmpty())?.let { return sheet(it, 422) }
        if (askCode) when (val c = code.check(purpose, s.id, req.form["code"].orEmpty())) {
            PanelCode.Check.Ok -> {}
            is PanelCode.Check.Wrong -> {
                logWifi("Wrong code typed for $what")
                return sheet(if (c.triesLeft > 0) manageText("manage.code.wrong", "count" to c.triesLeft) else manageText("manage.code.retry"), 401)
            }
            PanelCode.Check.NoCode -> return sheet(manageText("manage.code.timeout"), 401)
            is PanelCode.Check.Locked -> return sheet(lockedText(), 429)
        }
        val problem = onMain { done -> SettingsChange.wifi(item, network, req.form["password"].orEmpty(), done) }
        if (problem == PENDING) {
            logWifi("${who(s)} started a Wi-Fi change (still starting)")
            return HttpResponse.seeOther("$page?done=pending")
        }
        if (problem == null) {
            logWifi("${who(s)} started a Wi-Fi change")
            return HttpResponse.seeOther("$page?done=$DONE_WIFI")
        }
        logWifi("${who(s)} couldn't start a Wi-Fi change: $problem")
        // The code was used: another for the next try.
        return withCode(problem, 422)
    }

    /** A line for the Log about a Wi-Fi change: never the network's name, since the Log goes into the diagnostics. */
    private fun logWifi(line: String) = event(line)

    /** A line for the Log (named `log*` so i18n's UI-literal check recognizes it as a log line). */
    private fun logEvent(line: String) = event(line)

    /**
     * A sign-in's dialog: a user name and a new password, or Clear. The password is passed on to the item's
     * save and nowhere else: not to the Log, not back into the page when it didn't save. No route reads a
     * stored password back (maintainer, 2026-11-15).
     */
    private fun changeSignIn(req: HttpRequest, s: Session, viewer: ManagePages.Viewer, page: String,
                             key: String, what: String, item: SettingsItem.SignIn): HttpResponse {
        if (item.digits != null) return changePin(req, s, viewer, page, key)
        if (s.with == SignedInWith.HOME_ASSISTANT) {
            stillAdministrator(s, CheckFor.ACTION)?.let { problem ->
                logEvent("${who(s)} couldn't change $what: $problem")
                return settingsPage(host.status(), viewer, page.removePrefix("/"), ManagePages.Dialog.Edit(key, problem), code = 403, mine = s.id)!!
            }
        }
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
            return if (problem == null) HttpResponse.seeOther("/?done=$name") else backWith(s, Flash("/?done=failed", problem = problem))
        }
        fun runReboot(): HttpResponse = run("reboot", "reboot the panel", a::reboot)
        return when (req.path) {
            "/action/reload" -> run("reload", "reload the dashboard", a::reloadDashboard)
            "/action/restart" -> run("restart", "restart the app", a::restartApp)
            "/action/update" -> run("update", "check for updates", a::checkForUpdates)
            "/action/optimize" -> {
                if (s.with == SignedInWith.HOME_ASSISTANT) {
                    stillAdministrator(s, CheckFor.ACTION)?.let { problem ->
                        return html(403, pages.about(host.status(), viewer, host.optimization(), problem = problem))
                    }
                }
                if (host.optimize()) logEvent("${who(s)}: optimize the app")
                HttpResponse.seeOther("/about")
            }
            "/action/reboot" -> {
                if (!a.canReboot) return HttpResponse.seeOther("/")
                if (s.with == SignedInWith.HOME_ASSISTANT) {
                    stillAdministrator(s, CheckFor.ACTION)?.let { problem ->
                        logEvent("${who(s)}: reboot refused: $problem")
                        return html(403, pages.overview(host.status(), viewer, a, null, host.update(), problem = problem))
                    }
                    if (!answered(req.form["answer"], s.id, "overview", "reboot", SettingsItem.Action.RUN)) {
                        return html(200, rebootConfirmDialog(host.status(), viewer, ask(s.id, "overview", "reboot", SettingsItem.Action.RUN)))
                    }
                    runReboot()
                } else when (val shown = code.show(PURPOSE_REBOOT, manageText("manage.code.reboot"), s.id)) {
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
                PanelCode.Check.Ok -> runReboot()
                is PanelCode.Check.Wrong -> html(401, rebootDialog(host.status(), viewer,
                    if (c.triesLeft > 0) manageText("manage.code.wrong", "count" to c.triesLeft) else manageText("manage.code.retry")))
                PanelCode.Check.NoCode -> html(401, rebootDialog(host.status(), viewer, manageText("manage.code.timeout")))
                is PanelCode.Check.Locked -> html(429, rebootDialog(host.status(), viewer, lockedText()))
            }
            "/settings" -> changeSetting(req, s, viewer)
            in ManageRemote.ACTIONS -> remoteAction(req, s)
            ManageBackup.RESTORE -> backup.restore(req, s.id, who(s))
            ManageBackup.CANCEL -> backup.cancel(req, s.id)
            HA_ACCESS -> haAccess(s, pageOf(req))
            HA_KEEP -> haKeep(req, s)
            HA_FORGET -> haForget(s)
            in shards?.actions.orEmpty() -> shardsPost(req, s, viewer)
            ManageUsbDebugging.ALLOW, ManageUsbDebugging.REMOVE, ManageUsbDebugging.NET_ENABLE, ManageUsbDebugging.NET_DISABLE -> {
                val u = usb ?: return HttpResponse.text(404, manageText("manage.error.notFound"))
                if (s.with == SignedInWith.HOME_ASSISTANT) {
                    stillAdministrator(s, CheckFor.ACTION)?.let { problem ->
                        logEvent("${who(s)}: ADB change refused: $problem")
                        return securityResponse(403, host.status(), viewer, s.id, null, problem = problem)
                    }
                }
                u.post(req.path, req.form, who(s), homeAssistant = s.with == SignedInWith.HOME_ASSISTANT) ?: HttpResponse.text(404, manageText("manage.error.notFound"))
            }
            "/security/signout" -> {
                val id = req.form["id"].orEmpty()
                val target = sessions.list(haBase()).firstOrNull { it.id == id }
                if (sessions.revoke(id) == SessionStore.Revoked.NOT_SAVED) return notSaved()
                endSession(id)
                target?.let { event("${who(s)} signed out ${it.browser}") }
                if (id == s.id) HttpResponse.seeOther("/", mapOf("Set-Cookie" to clearCookie(SESSION)))
                else HttpResponse.seeOther("/security?done=signedout")
            }
            ManageOAuth.APPROVE -> oauthAnswer(req, s, viewer)
            "/security/clients/approve" -> {
                if (s.with != SignedInWith.HOME_ASSISTANT) {
                    logClients(ManageUsbDebugging.refusedWithoutHa(who(s), "approve an API client"))
                    securityResponse(403, host.status(), viewer, s.id, null, problem = manageText("manage.security.clientAdminApprove"))
                } else {
                    val (checkedHa, denied) = freshAdministrator(s)
                    if (denied != null) {
                        logClients(ManageUsbDebugging.refusedWithoutHa(who(s), "approve an API client"))
                        securityResponse(403, host.status(), viewer, s.id, null, problem = denied)
                    } else {
                        val id = req.form["id"].orEmpty()
                        val approved = pendingEnrollments.approve(id, clients, who(s), checkedHa)
                        if (approved != null) {
                            logClients("${who(s)} approved API client ${approved.name} (${approved.id}, scopes: ${approved.scopes.map { it.wire }.sorted().joinToString(", ")})")
                            HttpResponse.seeOther("/security?done=clientapproved")
                        } else {
                            securityResponse(404, host.status(), viewer, s.id, null, problem = manageText("manage.api.enrollmentExpired"))
                        }
                    }
                }
            }
            "/security/clients/create" -> createToken(req, s, viewer)
            "/security/clients/deny" -> {
                val id = req.form["id"].orEmpty()
                val denied = pendingEnrollments.deny(id)
                denied?.let { logClients("${who(s)} denied API client request ${it.name}") }
                HttpResponse.seeOther("/security?done=clientdenied")
            }
            "/security/clients/revoke" -> {
                val id = req.form["id"].orEmpty()
                val target = clients.list(haBase()).firstOrNull { it.id == id }
                when (clients.revoke(id)) {
                    SessionStore.Revoked.NOT_SAVED -> notSaved()
                    SessionStore.Revoked.NONE -> securityResponse(404, host.status(), viewer, s.id, null, problem = manageText("manage.api.clientNotFound"))
                    SessionStore.Revoked.DONE -> {
                        target?.let { logClients("${who(s)} revoked API client ${it.name} (${it.id})") }
                        HttpResponse.seeOther("/security?done=clientrevoked")
                    }
                }
            }
            else -> HttpResponse.text(404, manageText("manage.error.notFound"))
        }
    }

    /** A backup's upload, its body not yet read: only for a signed-in browser that sent this page's form. */
    private fun backupUpload(req: HttpRequest, s: Session?): HttpResponse {
        if (s == null || !uploadOk(req, s)) return HttpResponse.text(403, manageText("manage.error.expired"))
        return backup.upload(req, s.id) { why ->
            drop(req, ManageBackup.MAX_DRAIN)
            backWith(s, Flash(ManageBackup.PATH, problem = why))
        }
    }

    /** An upload's form is this session's: its token is in the address, since the body comes last. */
    private fun uploadOk(req: HttpRequest, s: Session): Boolean =
        req.query["csrf"]?.let { MessageDigest.isEqual(it.toByteArray(), s.csrf.toByteArray()) } ?: false

    // ------------------------------------------------------------------ shards (#940)

    /**
     * A shard's upload, its body not yet read: refused unless the browser is signed in, sent this page's form (its
     * token in the address, since the body comes last) and signed in with Home Assistant. Only then is the body read.
     */
    private fun shardUpload(req: HttpRequest, s: Session?): HttpResponse {
        val sh = shards ?: return HttpResponse.text(404, manageText("manage.error.notFound"))
        if (s == null || !uploadOk(req, s)) return HttpResponse.text(403, manageText("manage.error.expired"))
        val viewer = ManagePages.Viewer(who(s), s.csrf, homeAssistant = s.with == SignedInWith.HOME_ASSISTANT, host = req.headers["host"].orEmpty())
        if (!viewer.homeAssistant) {
            logShards(ManageUsbDebugging.refusedWithoutHa(who(s), "upload a shard"))
            return uploadRefused(req, s, manageText("manage.action.admin"))
        }
        return sh.post(this, req, s, viewer)
    }

    /** The Shards page's own posts: a link, an update, catalog actions, the install screen's answer. Home Assistant administrators only. */
    private fun shardsPost(req: HttpRequest, s: Session, viewer: ManagePages.Viewer): HttpResponse {
        val sh = shards ?: return HttpResponse.text(404, manageText("manage.error.notFound"))
        if (!viewer.homeAssistant) {
            logShards(ManageUsbDebugging.refusedWithoutHa(who(s), if (req.path.startsWith("/$SHARDS_PAGE/catalog/")) "manage shard catalogs" else "install or update a shard"))
            return shardsPage(s, viewer, manageText("manage.action.admin"), 403)
        }
        return sh.post(this, req, s, viewer)
    }

    /** A shard's upload didn't get in: its page says [why]. What's left of the file is read first, or the browser shows a lost connection. */
    internal fun uploadRefused(req: HttpRequest, s: Session, why: String): HttpResponse {
        drop(req)
        return backWith(s, Flash("/$SHARDS_PAGE", problem = why))
    }

    private val dropping = AtomicBoolean(false)

    /**
     * Reads what's left of a refused upload, for [UPLOAD_MS] at most and one at a time: each holds one of the server's few
     * workers. Another one meanwhile is left unread, and its browser may show a lost connection.
     */
    private fun drop(req: HttpRequest, atMost: Long = MAX_DROP) {
        if (!dropping.compareAndSet(false, true)) return
        try {
            req.bodyWithin(UPLOAD_MS)
            req.dropBody(atMost)
        } finally {
            dropping.set(false)
        }
    }

    internal fun shardsPage(s: Session, viewer: ManagePages.Viewer, problem: String?, status: Int): HttpResponse =
        settingsPage(host.status(), viewer, SHARDS_PAGE, problem = problem, code = status, mine = s.id)
            ?: HttpResponse.text(status, problem ?: "")

    /** A line for the Log about shards. */
    internal fun logShards(line: String) = event(line)

    /** A line for the Log about Manage API clients. */
    private fun logClients(line: String) = event(line)

    /** The panel couldn't store a sign-out: it holds until the app restarts, and the person should know. */
    private fun notSaved(): HttpResponse {
        event("A sign-out couldn't be saved; it holds until the app restarts")
        return HttpResponse.text(500, manageText("manage.auth.temporary"))
    }

    private fun rebootDialog(status: PanelStatus, viewer: ManagePages.Viewer, problem: String?): String =
        pages.codeDialog(pages.tab(status), manageText("manage.code.enter"), manageText("manage.code.restart"),
            "/confirm/reboot", manageText("manage.code.reboot"), "/", mapOf("csrf" to viewer.csrf), problem, danger = true,
            // The overview the reboot was asked from, dimmed behind the dialog.
            behindHtml = pages.overview(status, viewer, host.actions, null, host.update()).substringAfter("<body>").substringBeforeLast("</body>"))

    private fun rebootConfirmDialog(status: PanelStatus, viewer: ManagePages.Viewer, answer: String): String =
        pages.confirmDialog(pages.tab(status), manageText("manage.overview.rebootAsk"), manageText("manage.overview.rebootDetail"),
            "/action/reboot", manageText("manage.code.reboot"), "/", mapOf("csrf" to viewer.csrf, "answer" to answer), danger = true,
            // The overview the reboot was asked from, dimmed behind the dialog (no live-screen script).
            behindHtml = pages.overview(status, viewer, host.actions, null, host.update()).substringAfter("<body>").substringBeforeLast("</body>"))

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

    /** [why]: what the action that failed said itself. */
    private fun notice(done: String?, why: String? = null): ManagePages.Notice? = when (done) {
        // The page doesn't notice when it's back, and says this again when it's loaded anew: the link is the way to the page without it.
        "reboot" -> ManagePages.Notice(manageText("manage.change.reboot"), ManagePages.Notice.Tone.WORKING, again = true)
        OverviewAction.RESTART.key -> ManagePages.Notice(OverviewAction.RESTART.started(host.actions), ManagePages.Notice.Tone.WORKING, again = true)
        OverviewAction.UPDATE.key -> ManagePages.Notice(OverviewAction.UPDATE.started, ManagePages.Notice.Tone.WORKING, reloads = true)
        "signedout" -> ManagePages.Notice(manageText("manage.change.logout"))
        "clientapproved" -> ManagePages.Notice(manageText("manage.security.clientApproved"))
        "clientdenied" -> ManagePages.Notice(manageText("manage.security.clientDenied"))
        "clientrevoked" -> ManagePages.Notice(manageText("manage.security.clientRevoked"))
        "failed" -> ManagePages.Notice(why ?: manageText("manage.change.failed"), ManagePages.Notice.Tone.FAILED)
        "nocode" -> ManagePages.Notice(manageText("manage.code.rebootRequired"), ManagePages.Notice.Tone.FAILED)
        else -> OverviewAction.entries.firstOrNull { it.key == done }?.let { ManagePages.Notice(it.started) }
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

        /** The MCP Server shard's settings page. */
        private const val MCP_PAGE = "shard_${ManageApi.MCP_SERVICE}"

        /** How many sign-ins from another panel's page one address may start in [HANDOFF_WINDOW_MS]. */
        const val HANDOFFS_PER_WINDOW = 5
        const val HANDOFF_WINDOW_MS = 10_000L
        val HANDOFF_PAUSE: String get() = manageText("manage.auth.pause")

        /** How long a settings change may take before the answer is "still applying"; All panels' writes wait longer (#466). */
        const val SAVE_WAIT_MS = 20_000L

        /** All panels' line when the panel's Home Assistant address is an IPv6 literal, which its CSP can't name. */
        val IPV6_HA: String get() = manageText("manage.panels.ipv6")

        /** Every panel's Manage page is on this port; All panels finds the others by it (#466). */
        const val PORT = 8099

        /** All panels' scripts, served from the panel's assets (`manage/`). */
        const val SCRIPTS = "/manage/js/"
        val SCRIPT_FILES = setOf("panels.js", "panels-core.js", "panels-fleet.js", "panels-bits.js", "panels-cards.js", "panels-settings.js", "panels-scope.js", "panels-shards.js", "panels-boot.js", "remote.js", "remote-core.js", "overview.js", "overview-core.js", "security.js", "copy.js")

        /** CSP for Manage → Security when ADB controls are present (permits same-origin [ManagePages.SECURITY_SCRIPT] only). */
        val SECURITY_CSP = scriptCsp("data:", "'none'")

        /** A page with a script of the panel's own: [img] is where its pictures come from besides this panel, [connect] who it may talk to. */
        private fun scriptCsp(img: String, connect: String) =
            "default-src 'none'; script-src 'self'; style-src 'unsafe-inline'; img-src 'self' $img; font-src 'self'; connect-src $connect; base-uri 'none'; frame-ancestors 'none'; form-action 'self'"

        /** A page with this panel's screen (Remote, and the Overview for someone who may watch): its script talks to this panel, and draws the pictures it gets. */
        val REMOTE_CSP = scriptCsp("blob:", "'self'")

        /** How long Home Assistant's word that someone is an administrator holds for this panel's screen. */
        const val CONFIRM_MS = 5 * 60_000L
        /** When to ask again after it said nothing, for whoever is in control already. */
        private const val AGAIN_MS = 60_000L

        /** How long someone in control goes on without Home Assistant, from its last yes. */
        const val OUTAGE_MS = 15 * 60_000L

        /** How long a Home Assistant sign-in is kept for a Manage session, in memory: then it's ended there, and the next thing that needs it asks for a new one. */
        const val KEEP_MS = 12L * 3600 * 1000

        /** How long Home Assistant takes an access token (its ACCESS_TOKEN_EXPIRATION). */
        private const val ACCESS_MS = 30 * 60_000L

        /** All panels gets no token from a sign-in this close to its end: more than an install on several panels takes (panels-shards.js' LONGEST). */
        const val LAST_MS = 10 * 60_000L

        /** All panels asked this panel for something this recently: it's open, and may be in the middle of it. */
        const val IN_USE_MS = 2 * 60_000L

        /** As many pages as are told apart for one token; with more, none of them lets go of it. */
        private const val MAX_PAGES = 64

        /** A token All panels brought back ends its sign-in this long before it runs out: two sweeps. */
        private const val END_BEFORE_MS = 2 * 60_000L

        /** How long an app restart or a reboot waits for Home Assistant to end what's kept ([stopNow]), at most. */
        const val END_WAIT_MS = 2_000L

        /** How long a form's answer waits for the page that shows it ([Flash]). */
        private const val FLASH_MS = 60_000L

        /** As many of them wait for one browser; with more, the oldest goes. */
        private const val MAX_FLASHES = 16

        /** Which of them a page is to show, in its address. */
        private const val SAID = "said"

        /** How long a backup's upload, or what's left of a refused one, may take in all. */
        internal const val UPLOAD_MS = 60_000L

        /** The most of a refused upload that's read before its answer: about three packages of the largest size (ShardPackage.MAX_ZIP). */
        private const val MAX_DROP = 220L * 1024 * 1024

        /** How long a form waits for its browser to sign in: as long as the sign-in itself ([HaSignIn]). */
        private const val DRAFT_MS = 10 * 60_000L

        /** All panels' fresh access token from this session's kept Home Assistant sign-in, and its end (#466). */
        const val HA_ACCESS = "/manage/ha/access"
        const val HA_FORGET = "/manage/ha/forget"
        const val HA_KEEP = "/manage/ha/keep"
        /** A handoff's own long-lived token: HA's lifespan in days, and how long this panel uses it (an hour less). */
        const val LONG_LIVED_DAYS = 1
        const val LONG_LIVED_USE_MS = 23L * 3600 * 1000
        val MANAGE_ENDED: String get() = manageText("manage.panels.ended")
        val ADDRESS_RELOAD: String get() = manageText("manage.auth.reload")
        /** Revokes HA didn't take that one sweep tries again; the rest wait for the next. */
        const val RETRIES_PER_SWEEP = 4
        /** All panels' renewals at once; the web server has four workers. */
        const val MAX_HA_CALLS = 2
        val BUSY: String get() = manageText("manage.auth.busy")

        /** Where a page on another panel signs this browser in with its Home Assistant token (#466). */
        const val HANDOFF = "/manage/ha/token"

        /** [apply]'s answer while a change is still running. */
        private const val PENDING = ManageFleet.PENDING
        const val PURPOSE_SIGN_IN = "signin"
        const val PURPOSE_REBOOT = "reboot"
        /** A settings action that needs someone at the panel; the code's purpose names its section and key. */
        const val PURPOSE_ACTION = "action"
        /** A Wi-Fi change's sheet answers this (#660), and its page says so after ([sectionNotice]). */
        private const val WIFI_JOIN = "join"
        private const val DONE_WIFI = "wifi"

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
