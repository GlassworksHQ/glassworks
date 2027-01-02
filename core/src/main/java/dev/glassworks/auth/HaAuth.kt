/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.SignInNotStored
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.glassworks.i18n.Catalog
import dev.glassworks.manage.ManagePage
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.orWithout
import dev.glassworks.web.HaPageData
import dev.glassworks.web.WebContexts
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import dev.glassworks.glassworks
import dev.glassworks.frame.nodeName
import dev.glassworks.discovery.HaDiscovery
import dev.glassworks.discovery.HaUrls
import dev.glassworks.pocket.Home
import dev.glassworks.pocket.HomeConnection
import dev.glassworks.pocket.HomeFacts
import dev.glassworks.pocket.HomeTokens
import dev.glassworks.pocket.HomeProof
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.HomeReach
import dev.glassworks.pocket.Homes
import dev.glassworks.pocket.HomesMove
import dev.glassworks.pocket.PocketMode
import dev.glassworks.pocket.Where
import dev.glassworks.pocket.replaceRoute
import dev.glassworks.pocket.setup.TypedAddress
import dev.glassworks.relays.HomeAssistantReach
import dev.glassworks.setup.SetupChannelServer
import dev.glassworks.setup.SetupSignals
import dev.glassworks.platform.PanelAddress
import dev.glassworks.manage.PanelHosts
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardCompatibility
import dev.glassworks.dashboard.DashboardCheck
import dev.glassworks.dashboard.DashboardPlanner
import dev.glassworks.dashboard.HomeScreen
import dev.glassworks.dashboard.DashboardSession
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards
import dev.glassworks.setup.LanSetup
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private val T = Catalog("auth")

/**
 * The panel's Home Assistant credentials: the refresh token from the QR sign-in (stored in the
 * private `auth` prefs, never logged) and a cached access token. Process-wide; the sign-in server
 * is started by KioskService, the GeckoView bridge in MainActivity asks for access tokens.
 */
object HaAuth {
    /** Result for the frontend's `externalAuthSetToken(success, data)` callback. */
    sealed class Access {
        /**
         * [signIn] names the stored sign-in the token belongs to ([AccessTokenCache.generation]): it changes when the
         * panel is signed in again (as another user, or the same one anew), never when the token is only refreshed.
         */
        data class Ok(val accessToken: String, val expiresIn: Long, val signIn: Long = 0L,
            /** Where it may be used, even if it was fetched at the home's other address. */
            val base: String = "",
            /** The network that allowed that use in Pocket. Null on a wall panel. */
            val connection: HomeConnection? = null,
        ) : Access() {
            override fun toString() = "Ok(expiresIn=$expiresIn, signIn=$signIn)"
        }
        data class Failed(val reason: String, val signedOut: Boolean) : Access() {
            var signIn: Long = 0L
                private set
            /** Non-null when HA returned 403 (`access_denied` or plain 403): the description text (possibly empty). */
            var deniedReason: String? = null
                private set
            constructor(reason: String, signedOut: Boolean, signIn: Long) : this(reason, signedOut) {
                this.signIn = signIn
            }
            constructor(reason: String, signedOut: Boolean, signIn: Long, deniedReason: String?) : this(reason, signedOut, signIn) {
                this.deniedReason = deniedReason
            }
        }
    }

    /** The answer to a page whose home isn't the open one any more: no token, and no reason to say that it's signed out. */
    private val ANOTHER_HOME = Access.Failed("another_home", signedOut = false)

    /** How long a refused home's token isn't sent again by itself ([homeRefused]). */
    private const val REFUSED_WAIT_MS = 60_000L

    /**
     * Automatic retry waits after 403 / 400 `invalid_request` / plain 403 (HA's `@log_invalid_auth` counts each
     * toward `ip_ban`): at most 3 automatic retries (5 min, 30 min, 2 h), then only explicit or wake/network triggers.
     */
    internal val AUTH_ERROR_WAITS_MS = longArrayOf(5 * 60_000L, 30 * 60_000L, 2 * 60 * 60_000L)
    /** Minimum gap between scheduled denied-screen probes when a try fails without setting a longer wait (e.g. network_error). */
    internal const val DENIED_PROBE_FLOOR_MS = 30_000L
    /** Maximum length of Home Assistant's denied-reason text shown on screen (truncated on a Unicode code-point boundary). */
    internal const val DENIED_REASON_MAX_CHARS = 160
    /** Minimum gap between foreground / screen-wake / real network-change retries after an auth-error refusal. */
    internal const val WAKE_RETRY_MIN_MS = 10 * 60_000L
    /** A second tap on "Try again" this soon after the first one's answer is no new try. */
    internal const val MANUAL_RETRY_GAP_MS = 1_000L
    /** Growing waits for 5xx / unexpected 200 replies while HA restarts: 5 s doubling up to 30 s. */
    internal const val SERVER_FIRST_BACKOFF_MS = 5_000L
    internal const val SERVER_MAX_BACKOFF_MS = 30_000L

    /** How long someone waits for [checkAddress] at most. */
    private const val CHECK_MS = 20_000L

    /** And for one of the addresses to say that it's a Home Assistant: the next one may be the right one. */
    private const val EACH_MS = 6_000
    private const val ASKED_MOST = 16
    /** Test-replaceable monotonic clock (ms). */
    @Volatile internal var clock: () -> Long = android.os.SystemClock::elapsedRealtime

    /** The Manage log reads it as "Setup" (S1Manage.logSource). */
    private const val LAN_TAG = "Glassworks.SetupChannel"
    /** Tight timeout for the sign-in dashboard lookup so it finishes fast on the LAN and never stalls sign-in. */
    private const val DASHBOARDS_TIMEOUT_MS = 2_000
    private const val SIGNIN_DASHBOARDS_WAIT_MS = 2_000L
    /** Minimum wait before [ensureDashboards] retries after a failed lookup (setup polls every 2 s). */
    internal const val DASHBOARDS_RETRY_MS = 30_000L
    private const val PERSON_WAIT_MS = 30_000L

    /** How long [finishSignOuts] waits before it asks again, how often before slowing down, the slow wait, and the wait between keep-asking proofs. */
    private const val FINISH_AGAIN_MS = 30_000L
    private const val FINISH_SLOW_MS = 10 * 60_000L
    private const val KEEP_CONFIRM_MS = 5_000L
    private const val FINISH_TRIES = 10

    private lateinit var prefs: KioskPrefs
    private val main = Handler(Looper.getMainLooper())
    private var exec = authThread() // replaced only by [homeChanged], under [homeLock]
    private fun authThread() = Executors.newSingleThreadExecutor { r -> Thread(r, "ha-auth").apply { isDaemon = true } }

    /**
     * Held while the open home changes ([openHome]) and while a token request reads which one it is, whose sign-in and what
     * is cached: none of them is ever one home's with another's. A wall panel has no homes, and one sign-in at a time.
     */
    private val homeLock = Any()

    /** Glassworks Pocket's open home, or null on a wall panel ([KioskPrefs.homeId]). */
    private fun home(): String? = if (::prefs.isInitialized) prefs.homeId else null

    /** A phone's log has no addresses: whoever helps someone with the app reads it. A wall panel's has them, as ever. */
    private val inPocket: Boolean get() = app?.let(PocketMode::keepsQuiet) == true

    /**
     * Whether what was asked for [asked] still is for the open home. Null, a wall panel's, always is: a home's page asks
     * with none only while the key store was out as it opened, and it's closed before another home opens.
     */
    private fun stillHome(asked: String?) = asked == null || asked == home()

    private fun onAuthThread(block: () -> Unit) = synchronized(homeLock) { exec.execute(block) }
    /** Read timeout on `/auth/token`: past a 10 s mobile-data blackout so a valid answer arriving right after isn't dropped. */
    internal const val TOKEN_READ_TIMEOUT_MS = 16_000
    /** What the token requests go through; replaceable in tests. */
    @Volatile internal var http: HttpPoster = UrlConnectionPoster(timeoutMs = 10_000, readTimeoutMs = TOKEN_READ_TIMEOUT_MS)
    private val tokens = HaTokenClient(object : HttpPoster {
        override fun postForm(url: String, body: String) = http.postForm(url, body)
        override fun get(url: String, maxBytes: Int) = http.get(url, maxBytes)
    })
    private val cache = AccessTokenCache()
    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private val dashboardsFetchedFor = AtomicReference<StoredAuth?>(null)
    @Volatile private var dashboardsRetryAfter = 0L
    private fun Access.Ok.socket(url: String) =
        if (connection == null) WsHaSocket.connect(url) else WsHaSocket.connect(url, connection)

    private fun gateway(access: Access.Ok) = HaGatewayClient(tokens) { access.socket(it) }

    private fun dashboardGateway(access: Access.Ok) = HaGatewayClient(tokens) { url ->
        WsHaSocket.connect(url, access.connection ?: dev.glassworks.net.HappyEyeballs(), DASHBOARDS_TIMEOUT_MS, DASHBOARDS_TIMEOUT_MS)
    }

    /** Fetches the user's Lovelace dashboards over HA's websocket; replaceable in tests. */
    @Volatile var dashboardClient: ((base: String, token: String) -> List<Dashboard>?)? = null

    /** Who a token is, as Home Assistant answers; replaceable in tests. */
    @Volatile internal var personClient: ((base: String, token: String) -> dev.glassworks.manage.WhoIs)? = null
    private var server: HttpServer? = null
    /**
     * The sign-in server's pending sign-ins ([signInStates]), made once per process and kept across server restarts, so
     * a factory reset drops the ones the live server holds ([forgetPendingSignIns]).
     */
    @Volatile private var signInStates: StateStore? = null
    /** The Manage page while the server runs: the settings menu's Overview shows and does what its Overview does. */
    var manage: ManagePage? = null
        private set

    /**
     * "Join Home Assistant's Thread network" (ThreadJoin): the panel's own token first, else a one-off
     * administrator sign-in through the sign-in server's `/thread`. The service sets [ThreadJoin.deliver].
     */
    val threadJoin: ThreadJoin = ThreadJoin(
        client = HaThreadClient { url -> WsHaSocket.connect(url) },
        tokens = tokens,
        haBase = { if (::prefs.isInitialized) prefs.haBase else null },
        panelToken = { done ->
            if (!signedIn) done(null)
            else accessToken(force = false) { a -> done((a as? Access.Ok)?.accessToken) }
        },
        tokenBase = { signedInBase },
        exec = { onAuthThread(it::run) },
    )

    @Volatile private var app: Context? = null

    /** The refresh token this process last saw stored, or null when none or not read yet: whether a new one replaced it. */
    @Volatile private var knownRefreshToken: String? = null

    /** Result of [changeAuthLocked] under [homeLock]; caller runs [afterAuthChange] outside [homeLock]. */
    private class AuthChange(
        val old: StoredAuth?,
        val now: StoredAuth?,
        val epoch: Long,
        val beforeToken: String?,
        val reload: Boolean,
        val wasRefused: Boolean,
        val wasDenied: Boolean,
        val changed: Boolean,
        val cleared: Boolean,
        val forgetWarm: Boolean = false,
        /** Somebody signed out, rather than the sign-in having run out. */
        val deliberate: Boolean = false,
        val notSaved: Boolean = false,
        /** Whose [old] was when another took its place ([KioskPrefs.signInsHome]). */
        val oldHome: String? = null,
    )

    /**
     * The ONE place in the process that writes or removes stored credentials (`prefs.auth`): under [homeLock] it
     * checks [expectedEpoch], writes or removes credentials, bumps the sign-in number, clears both the stored
     * dashboard list and [Dashboards.latest], and returns the old sign-in and new number together.
     * Caller runs [afterAuthChange] outside [homeLock].
     */
    private fun changeAuthLocked(
        next: StoredAuth?,
        first: TokenResult.Ok? = null,
        expectedEpoch: Long? = null,
        restored: Boolean = false,
        write: Boolean = true,
        target: KioskPrefs = prefs,
        /** Home Assistant is to be told ([signOut]): what that takes is kept in the same save. */
        ending: Boolean = false,
        deliberate: Boolean = false,
    ): AuthChange {
        val read = runCatching { target.authState() }.getOrElse { AuthRead.Unavailable }
        val prev = (read as? AuthRead.Present)?.auth
        val epoch = cache.generation()
        fun unchanged(notSaved: Boolean = false) = AuthChange(
            prev, prev, epoch, null, reload = false, wasRefused = false, wasDenied = false, changed = false, cleared = false, notSaved = notSaved,
        )
        if (expectedEpoch != null && epoch != expectedEpoch) return unchanged()
        if (restored && next != null && knownRefreshToken == next.refreshToken) return unchanged()
        val beforeToken = knownRefreshToken ?: prev?.refreshToken
        val had = read !is AuthRead.Absent
        if (next != null) {
            val replacing = beforeToken != null && beforeToken != next.refreshToken
            // Manage and the page's "Use another account" both come here. Neither credential
            // carries a user id, so a new refresh token may belong to another person.
            val oldHome = target.signInsHome() // before the next one is stored, which is the present one's
            if (write && !restored) target.storeAuth(next, retire = had && prev?.refreshToken != next.refreshToken, ending = prev.takeIf { ending }, keepEnding = ending)
            if (!restored || replacing) {
                target.dashboardsJson = ""
                Dashboards.clear()
                dashboardsFetchedFor.set(null)
                dashboardsRetryAfter = 0L
            }
            val wasRefused = clearRefusedLocked()
            val wasDenied = clearDeniedLocked()
            clearBackoffLocked()
            when {
                first != null -> cache.replace(first.accessToken, first.expiresIn)
                !restored || replacing -> cache.clear()
                else -> cache.drop()
            }
            knownRefreshToken = next.refreshToken
            return AuthChange(prev, next, cache.generation(), beforeToken, true, wasRefused, wasDenied, changed = true, cleared = true, oldHome = oldHome)
        }
        // First: screens read these without the lock, and must not find them beside a sign-in that's gone.
        val refusedBefore = refused
        val deniedBefore = accessDenied
        val wasRefused = clearRefusedLocked()
        val wasDenied = clearDeniedLocked()
        try {
            // Deliberate sign-out clears the page even after expiry already removed the token.
            if (write) target.storeAuth(null, retire = deliberate, ending = prev.takeIf { ending })
        } catch (e: SignInNotStored) {
            // The panel may already have revoked the token. Refresh on demand, in the same sign-in.
            cache.drop()
            refused = refusedBefore
            accessDenied = deniedBefore
            AuthLog.w("${e.message}; the sign-in stays")
            return unchanged(notSaved = true)
        }
        clearBackoffLocked()
        target.dashboardsJson = ""
        cache.clear()
        dashboardsFetchedFor.set(null)
        dashboardsRetryAfter = 0L
        Dashboards.clear()
        knownRefreshToken = null
        return AuthChange(
            prev, null, cache.generation(), beforeToken, had || deliberate, wasRefused, wasDenied,
            changed = true, cleared = true, forgetWarm = true, deliberate = deliberate,
        )
    }

    /** Outside [homeLock]: clears compatibility cache, updates warm start, and announces the change to screens. */
    private fun afterAuthChange(c: AuthChange, notify: Boolean = true) {
        if (!c.changed) return
        DashboardCompatibility.clear()
        if (c.deliberate && home() == null) { endCheck(); prefs.signedInPerson = ""; personLeft() }
        if (c.forgetWarm) {
            app?.cacheDir?.let(HaPageData::forgetWarmStart)
        } else if (!(c.beforeToken == null && home() != null)) {
            app?.cacheDir?.let { HaPageData.signInReplaced(it, c.beforeToken, c.now?.refreshToken) }
        }
        if (c.wasRefused) sayRefused()
        if (c.wasDenied) sayDenied()
        if (notify && c.reload) notifyChanged()
    }

    @Synchronized
    fun init(context: Context) {
        if (!::prefs.isInitialized) prefs = KioskPrefs(context.applicationContext)
        app = context.applicationContext
        HaPageData.space = prefs.homeSpace
    }

    /** Single atomic read of the stored sign-in (present, absent, or Keystore temporarily unavailable). */
    val authState: AuthRead get() = if (::prefs.isInitialized) prefs.authState() else AuthRead.Absent

    /**
     * Signed in to the dashboard's Home Assistant: what every screen means by "signed in" (the setup screen, the
     * phone's setup page, Manage, the settings menu, HA's *Signed in* sensor). False after Home Assistant moved
     * ([movedAway]), although the old sign-in is still stored (#467).
     */
    val signedIn: Boolean get() = stored != null
    val signInGeneration: Long get() = cache.generation()

    /** The HA base URL the stored token belongs to, if a sign-in is stored (also after a move). */
    val signedInBase: String? get() = (authState as? AuthRead.Present)?.auth?.haBase

    /** The stored sign-in, if it is for the dashboard's Home Assistant (see [signedIn]); its token is redacted from toString. */
    val stored: StoredAuth? get() = (authState as? AuthRead.Present)?.auth?.takeIf { it.isFor(prefs.haBase) }

    /**
     * Signed in, but the dashboard's Home Assistant is at another address than the sign-in's ([StoredAuth.isFor]):
     * no token goes anywhere, and the setup screen asks for the sign-in again (#467).
     */
    val movedAway: Boolean get() = (authState as? AuthRead.Present)?.auth?.isFor(prefs.haBase) == false

    /**
     * Nobody has signed in on this wall panel yet, since it was installed or reset: then the sign-in has a tip about a user of
     * the panel's own. Not in Glassworks Pocket, which is somebody's own.
     */
    val firstSignIn: Boolean
        get() = ::prefs.isInitialized && authState == AuthRead.Absent && prefs.signedInPerson == null && home() == null && !inPocket

    /** Listener gets the new signed-in state on the main thread. */
    fun addListener(l: (Boolean) -> Unit) { listeners += l }
    fun removeListener(l: (Boolean) -> Unit) { listeners -= l }

    private val personListeners = CopyOnWriteArrayList<() -> Unit>()

    /**
     * Whoever had the panel doesn't any more: somebody signed out, or another person signed in. Any thread. The same person
     * signing in again, after the sign-in ran out, isn't one. A wall panel's: Pocket has no list of its own to clear.
     */
    fun addPersonListener(l: () -> Unit) { personListeners += l }
    fun removePersonListener(l: () -> Unit) { personListeners -= l }
    private fun personLeft() = personListeners.forEach { runCatching { it() } }

    /** How often somebody has signed in on this wall panel since the app started: what was about the last sign-in is over then. */
    @Volatile var signIns = 0
        private set

    /** A new sign-in, [since] when, and who had the panel [before] it: whether somebody left isn't known yet. */
    private class PersonCheck(val before: String?, val since: Long) {
        /** Home Assistant turned the token away: asking again changes nothing, and each try counts toward its IP ban (#4789). */
        @Volatile var refused = false
    }
    @Volatile private var personCheck: PersonCheck? = null

    /** [personCheck], also one from before the app restarted ([KioskPrefs.personBefore]): its time counts from here. */
    private fun check(): PersonCheck? = personCheck ?: if (prefs.personBefore == null) null else synchronized(homeLock) {
        personCheck ?: prefs.personBefore?.let { PersonCheck(it, clock()) }?.also { personCheck = it } // settled meanwhile, perhaps
    }

    private fun endCheck() { personCheck = null; prefs.personBefore = null }

    /** Somebody signed in; in the same step as the sign-in is stored, so no token comes in between. Who, Home Assistant says with the first token the page gets ([askPerson]): this asks for none of its own. */
    private fun signedInAnew() {
        if (home() != null) return
        signIns++
        synchronized(homeLock) {
            if (stored == null) return
            val before = check().let { if (it != null) it.before else prefs.signedInPerson }
            personCheck = PersonCheck(before, clock())
            prefs.personBefore = before
            prefs.signedInPerson = ""
        }
    }

    /** A wall panel has a token of [from]: asks who that is, unless it's known. */
    private fun askPerson(from: StoredAuth, ok: Access.Ok) {
        if (!prefs.signedInPerson.isNullOrEmpty()) return
        Thread({
            val who = if (stillFor(ok, from.haBase, null)) runCatching { (personClient ?: gateway(ok)::whoIs)(from.haBase, ok.accessToken) }.getOrNull() else null
            if (who == dev.glassworks.manage.WhoIs.Refused) synchronized(homeLock) { if (stored == from) check()?.refused = true }
            personIs(from, (who as? dev.glassworks.manage.WhoIs.Known)?.user?.id)
        }, "ha-person").apply { isDaemon = true }.start()
    }

    /**
     * [from] is [person]'s. After a new sign-in, anybody but the one before is another person, and so is one nobody can name.
     * A panel that never learned who had it ([KioskPrefs.signedInPerson]) clears nothing for that.
     */
    private fun personIs(from: StoredAuth?, person: String?) {
        val another = synchronized(homeLock) {
            if (from == null || stored != from) return // the sign-in that came in between is asked about itself
            val check = check()
            // No answer isn't an answer: asked again until the time is up ([personTick]).
            if (person == null && check != null && !overdue(check)) return
            endCheck()
            if (person != null || check != null) prefs.signedInPerson = person.orEmpty()
            check?.before != null && (person == null || person != check.before)
        }
        if (another) personLeft()
    }

    private fun overdue(c: PersonCheck) = clock() - c.since >= PERSON_WAIT_MS

    /**
     * Every few seconds while nobody has said who signed in: asks again, with the token the page has and never for a new one.
     * After [PERSON_WAIT_MS] it counts as another person.
     */
    fun personTick() {
        if (!::prefs.isInitialized || home() != null) return
        val check = check() ?: return
        if (overdue(check)) return personIs(stored, null)
        if (check.refused) return
        val (from, token) = synchronized(homeLock) { stored to cache.get()?.let { Access.Ok(it, cache.secondsLeft(), cache.generation(), stored?.haBase.orEmpty()) } }
        if (from != null && token != null) askPerson(from, token)
    }

    /**
     * Asks [base]'s Home Assistant who the panel's stored sign-in is (`auth/current_user`) and answers
     * with the name, or null, on a thread of its own: the page's token refreshes don't wait for it.
     */
    fun askAccount(base: String, done: (String?) -> Unit) {
        val home = home()
        accessToken(force = false, home) { a ->
            val ok = a as? Access.Ok ?: return@accessToken done(null)
            Thread({
                done(if (stillFor(ok, base, home)) gateway(ok).currentUser(base, ok.accessToken)?.name else null)
            }, "ha-account").apply { isDaemon = true }.start()
        }
    }

    /** Asks the sign-in's Home Assistant who it is and how its theme looks ([HaGatewayClient.greeting]), on a thread of its own. */
    internal fun askGreeting(done: (HaGatewayClient.Greeting?) -> Unit) {
        val from = stored ?: return done(null)
        val base = from.haBase
        val home = home()
        accessToken(force = false, home) { a ->
            if (stored != from) return@accessToken askGreeting(done) // as in [askThreadNetwork]
            val ok = a as? Access.Ok ?: return@accessToken done(null)
            Thread({
                done(if (stillFor(ok, base, home)) runCatching { gateway(ok).greeting(base, ok.accessToken) }.getOrNull() else null)
            }, "ha-greeting").apply { isDaemon = true }.start()
        }
    }

    /**
     * Whether the sign-in's Home Assistant has a Thread network, for setup's question about the radio. Never the network's
     * dataset. On a thread of its own.
     */
    fun askThreadNetwork(done: (ThreadKnown) -> Unit) {
        val from = stored ?: return done(ThreadKnown.UNKNOWN)
        val base = from.haBase
        val home = home()
        accessToken(force = false, home) { a ->
            // Another sign-in came in between: its token is for its own Home Assistant, which is the one to ask now.
            if (stored != from) return@accessToken askThreadNetwork(done)
            val ok = a as? Access.Ok ?: return@accessToken done(ThreadKnown.UNKNOWN)
            Thread({
                done(if (stillFor(ok, base, home)) runCatching { HaThreadClient { url -> ok.socket(url) }.hasPreferred(base, ok.accessToken) }.getOrDefault(ThreadKnown.UNKNOWN) else ThreadKnown.UNKNOWN)
            }, "ha-thread-known").apply { isDaemon = true }.start()
        }
    }

    /**
     * Asks the dashboard's Home Assistant for the signed-in user's profile language
     * ([HaGatewayClient.profileLanguage]) and answers on a thread of its own: null when it couldn't ask or HA didn't
     * answer. Only to the Home Assistant of the sign-in stored when it starts ([ProfileLanguageAsk]). For
     * dev.glassworks.i18n.PanelLanguage.
     */
    fun askProfileLanguage(done: (HaGatewayClient.ProfileLanguage?) -> Unit) {
        val home = home()
        var given: Access.Ok? = null
        ProfileLanguageAsk.ask(
            stored = { stored },
            token = { got -> accessToken(force = false, home) { a -> given = a as? Access.Ok; got(given?.accessToken) } },
            background = { work -> Thread(work, "ha-language").apply { isDaemon = true }.start() },
            read = { base, token -> given?.takeIf { stillFor(it, base, home) }?.let { gateway(it).profileLanguage(base, token) } },
            done = done,
        )
    }

    /** Posts to the main looper; replaceable in tests to verify workers never post while holding [homeLock]. */
    @Volatile internal var postMain: (() -> Unit) -> Unit = { main.post(it) }

    private fun notifyChanged() {
        postMain {
            val v = signedIn
            listeners.forEach { runCatching { it(v) } }
        }
    }

    /**
     * Starts the panel's web server on [OAuth.SIGNIN_PORT] (retries if the port is busy): the QR-code
     * sign-in pages ([SignInServer]) and, behind them, the app's Manage page ([dev.glassworks.Glassworks.managePage], #33).
     */
    @Synchronized
    internal fun startServer(context: Context, panel: (String) -> PanelFlow.Panel?) {
        init(context)
        if (server != null) return
        // One store for the process: a bind retry keeps the Manage page, and the sign-in server inside it, built with it.
        val states = signInStates ?: signInStates(prefs).also { signInStates = it }
        // A sign-in started while a .local Home Assistant had no address yet trades its code through the one found since.
        // Once signed in, only a Manage session may replace the sign-in (signedIn).
        val signIn = SignInServer(OAuth.SIGNIN_PORT, { prefs.haBase }, tokens, ::onSignedIn, states, thread = threadJoin,
            reach = prefs::route, signedIn = { signedIn }, onPhone = dev.glassworks.setup.SetupSignals::onPhone,
            onScreen = { dev.glassworks.setup.SetupSignals.code }, firstSignIn = { firstSignIn },
            icons = { name -> runCatching { context.assets.open("manage/$name").use { it.readBytes() } }.getOrNull() })
        signIn.approval = approval ?: panelApproval(context.applicationContext, panel).also { approval = it }
        // A Manage page that can't load (a class Android 6 refuses, #435) leaves the QR pages up, and the app with them.
        val m = manage ?: orWithout("The Manage page", { AuthLog.w(it) }) {
            val page = context.glassworks.managePage(context, signIn, tokens, prefs)
            try {
                page.startLog()
            } catch (e: Throwable) {
                // What did start stops, and a later start builds the page again rather than reuse this one.
                runCatching { page.stopLog() }
                throw e
            }
            page
        }?.also { manage = it }
        val frame = context.glassworks.frame
        // The ESPHome name, from the MAC PanelDevice saved (a panel that never announced itself has none yet).
        val ownHosts = PanelHosts.cached { PanelHosts.now(prefs.deviceMac.takeIf { it.isNotEmpty() }?.let(frame::nodeName)) { msg, e -> AuthLog.w("$msg: $e") } }
        val s = m?.http(OAuth.SIGNIN_PORT) ?: qrOnly(signIn, ownHosts)
        // Setup over the LAN (#34) shares the port: the setup channel's own loop, gated by pairing with the panel's code.
        val lan = LanSetup(
            serve = SetupChannelServer.lan(context, context.glassworks),
            code = context.glassworks.panelCode,
            ownHosts = ownHosts,
            // The setup hotspot's key shows only on the panel's screen, so anyone on it can see the screen (#197).
            pairingOpen = { prefs.lanPairingOpen || context.glassworks.setupHotspot?.isOn == true },
            event = { msg -> android.util.Log.i(LAN_TAG, msg) },
            onDone = { main.post { context.glassworks.setupHotspot?.cancel(); context.glassworks.settleDeviceSteps(context) } },
            // A phone on the setup hotspot: the screen then shows the setup page's address (#460).
            phoneJoin = dev.glassworks.setup.PhoneJoin(
                hotspot = { context.glassworks.setupHotspot },
                isClient = { dev.glassworks.platform.HotspotAddress.isClient(context, it) },
                post = { main.post(it) },
            ),
            // The page (kiln/apps/kiln/lan) is in the assets; its font is the app's own Inter.
            files = { name ->
                runCatching {
                    if (name == "inter.ttf") context.resources.openRawResource(dev.glassworks.core.R.font.inter).use { it.readBytes() }
                    else context.assets.open("setup/$name").use { it.readBytes() }
                }.getOrNull()
            },
        )
        s.front = lan::handle
        context.glassworks.lanSetup = lan
        try {
            s.start()
            server = s
        } catch (e: IOException) {
            AuthLog.w("Cannot listen on ${OAuth.SIGNIN_PORT}: ${e.message}; retrying in 10 s")
            // Cancelled by stopServer: a stopped service mustn't get its web server back (CodeRabbit on #534).
            val retry = Runnable { bindRetry = null; startServer(context, panel) }
            bindRetry = retry
            main.postDelayed(retry, 10_000)
        }
    }

    /**
     * The sign-in server's pending sign-ins, saved in [prefs]: the app restarts when Home Assistant's address first goes
     * in, often while a sign-in is open at Home Assistant (Kiln's Home Assistant step), and it must still be known when
     * Home Assistant sends the person back to the new process.
     */
    internal fun signInStates(prefs: KioskPrefs) = StateStore(
        saved = object : SavedSignIns {
            override fun read() = prefs.pendingSignIns
            override fun write(text: String?) { prefs.pendingSignIns = text }
        },
        mono = android.os.SystemClock::elapsedRealtime,
    )

    /**
     * Forgets every sign-in in progress (a factory reset): the running server's first, so none finishes before the app
     * restarts and nothing it saves later brings them back, then the saved copy. False when that couldn't be removed.
     */
    @Synchronized // with startServer, which makes the store: a reset never runs between its read of the saved copy and this
    fun forgetPendingSignIns(context: Context): Boolean {
        init(context)
        approval?.stop()
        signInStates?.clear()
        return try { prefs.pendingSignIns = null; true } catch (e: SignInNotStored) { AuthLog.w(e.message ?: "pending sign-ins not removed"); false }
    }

    /** The pending retry when the port was busy, until it runs or [stopServer] cancels it. */
    private var bindRetry: Runnable? = null

    /**
     * The web server with only the QR-code pages, for when the Manage page can't load. It answers only to the panel's own
     * names, as the Manage page does (DNS rebinding), and no browser holds a Manage session here.
     */
    internal fun qrOnly(signIn: SignInServer, ownHosts: () -> Set<String>): HttpServer = HttpServer(OAuth.SIGNIN_PORT, { req ->
        if (!dev.glassworks.manage.ManageServer.hostAllowed(req.headers["host"], ownHosts())) HttpResponse.text(400, T("auth.page.panel_address"))
        else {
            val r = signIn.handle(SignInServer.Request(req.method, req.path, req.query, req.headers, body = req.body))
            HttpResponse(r.status, r.headers, r.body)
        }
    })

    /** What the Manage page has to end in Home Assistant before the app restarts ([ManagePage.beforeRestart]); then [done], on the main thread. */
    fun beforeRestart(done: () -> Unit) = manage?.beforeRestart(done) ?: done()

    @Synchronized
    fun stopServer() {
        approval?.stop()
        approval = null
        bindRetry?.let(main::removeCallbacks)
        bindRetry = null
        server?.stop()
        server = null
        manage?.stop()
        manage = null
    }

    private var approval: PanelApproval? = null

    private fun panelApproval(context: Context, panel: (String) -> PanelFlow.Panel?) = PanelApproval(
        here = here@{
            if (inPocket || home() != null) return@here null
            val (network, address) = PanelAddress.active(context) ?: return@here null
            val device = panel(address) ?: return@here null
            val base = prefs.haBase?.let(OAuth::trimBase) ?: return@here null
            if (OAuth.origin(base) != base || prefs.route(base).url != base) return@here null
            PanelApproval.Site(device, network, base)
        },
        window = { SetupSignals.invitation },
        generation = { signInGeneration },
        saved = { prefs.auth == it && signedIn },
        waiting = { !prefs.haSetupSkipped && !prefs.haSeen && !prefs.apiEncryption && !SetupSignals.haSubscribed },
        client = acquire@{ site, epoch, current, waiting ->
            if (!current() || !waiting()) return@acquire null
            val ready = java.util.concurrent.CountDownLatch(1)
            var answer: Access.Ok? = null
            accessToken(false) { answer = it as? Access.Ok; ready.countDown() }
            if (!ready.await(8, java.util.concurrent.TimeUnit.SECONDS)) return@acquire null
            val access = answer ?: return@acquire null
            PanelFlow(site.base, access.accessToken, {
                access.signIn == epoch && access.base == site.base && current() && signedIn && stillFor(access, site.base)
            }, waiting)
        },
    )

    private fun onSignedIn(auth: StoredAuth, first: TokenResult.Ok) {
        val change = synchronized(homeLock) { changeAuthLocked(auth, first = first).also { signedInAnew() } }
        dashboardsFetchedFor.set(auth)
        // Announce teardown immediately after credentials change, before waiting on B's dashboard list (#4789).
        afterAuthChange(change)
        AuthLog.i("Refresh token stored")
        dev.glassworks.setup.SetupSignals.onPhone(null)
        revokeReplaced(change, auth, prefs.haBase)
        if (home() == null) askPerson(auth, Access.Ok(first.accessToken, first.expiresIn, change.epoch, auth.haBase))
        fetchDashboards(auth, Access.Ok(first.accessToken, first.expiresIn, change.epoch, auth.haBase), waitMs = SIGNIN_DASHBOARDS_WAIT_MS, home())
    }

    /**
     * A wall panel's sign-in that [next] replaced (maybe another user's) is revoked, best effort: Home Assistant then
     * closes every connection still authenticated with it, so none runs on as the old user. Only its own one hears of it ([isAtHome]).
     */
    private fun revokeReplaced(change: AuthChange, next: StoredAuth, base: String?) {
        val old = change.old ?: return
        if (!old.revokeWhenReplacedBy(next, base)) return
        if (synchronized(homeLock) { old.refreshToken in inHand || prefs.endingSignIns()?.any { it.auth == old } == true }) return
        onAuthThread {
            if (isAtHome(old, change.oldHome)) AuthLog.i("Replaced sign-in revoke ${if (tokens.revoke(old)) "confirmed" else "not confirmed"}")
            else notRevoked("sign-in-replaced")
        }
    }

    /**
     * Stores [auth] atomically under [homeLock] with a new sign-in number: for panel login (`PageAuth`),
     * Pocket login (`PageAuth` for [home]), and first-run setup (`SetupHome`). Throws [SignInNotStored] if
     * the keystore cannot write it.
     */
    internal fun storeSignIn(
        auth: StoredAuth,
        how: String,
        home: String? = null,
        on: HomeNetwork? = null,
        notify: Boolean = true,
        target: KioskPrefs = prefs,
    ) {
        var replaced: Triple<StoredAuth, HomeNetwork?, Home>? = null // Pocket's, and the network it may go over
        val change = synchronized(homeLock) {
            val homes = target.homes
            replaced = homes?.get(home.orEmpty())?.let { h ->
                val (old, net) = toRevoke(homes, h)
                old?.takeIf { it.revokeWhenReplacedBy(auth, it.haBase) }?.let { Triple(it, net, h) }
            }
            if (home != null && homes != null && homes.current?.id != home) {
                val old = homes.signIn(home)
                homes.keepSignIn(home, auth, retire = old != null && old.refreshToken != auth.refreshToken)
                homes.change(home) { it.copy(dashboards = "") }
                null
            } else changeAuthLocked(auth, target = target).also { signedInAnew() }
        }
        if (home != null) signedInAt(home, auth.haBase, on)
        replaced?.let { (old, net, h) -> revokeApart(old, net, h, "sign-in-replaced") }
        if (change == null) return
        afterAuthChange(change, notify = notify)
        AuthLog.i("$how${signedInBase?.takeIf { !inPocket }?.let { " for $it" } ?: ""}")
        if (target.homes == null) revokeReplaced(change, auth, target.haBase)
        if (notify) {
            ensureDashboards()
            ensureHomeName()
        }
    }

    /** Clears the stored sign-in atomically under [homeLock] (first-run setup teardown). Returns `(cleared, oldAuth)`. */
    internal fun clearSignIn(how: String, target: KioskPrefs = prefs): Pair<Boolean, StoredAuth?> {
        val change = synchronized(homeLock) { changeAuthLocked(next = null, target = target, deliberate = true) }
        afterAuthChange(change)
        if (change.cleared) AuthLog.i(how)
        return change.cleared to change.old
    }

    /**
     * The sign-in of the Home Assistant whose place on the panel ended goes with it ([KioskPrefs.signInEnded]): its tokens, and
     * the page that has one. The home in Pocket it came from goes first. Only here: no address hears of it.
     */
    fun endWithPlace() {
        if (!::prefs.isInitialized) return
        if (prefs.lentEnded) HomesMove.endLent(prefs)
        if (!prefs.signInEnded) return
        val change = synchronized(homeLock) { if (prefs.homes == null && prefs.signInEnded) changeAuthLocked(next = null, deliberate = true) else return }
        afterAuthChange(change)
        if (change.changed) AuthLog.i("The sign-in ended with the place of its Home Assistant")
    }

    /**
     * A sign-in went into the stored settings by another way than the QR code's: an installer carried it over a
     * reinstall (SecretHandover, #584). Forgets any cached token and tells the screens. [how] starts the log line.
     */
    fun signInStored(how: String, restored: Boolean = false) {
        val change = synchronized(homeLock) {
            when (val read = runCatching { prefs.authState() }.getOrElse { AuthRead.Unavailable }) {
                AuthRead.Unavailable -> return
                is AuthRead.Present -> changeAuthLocked(read.auth, restored = restored, write = false).also { if (it.changed) signedInAnew() }
                AuthRead.Absent -> changeAuthLocked(null, restored = restored, write = false)
            }
        }
        if (!change.changed) return
        afterAuthChange(change)
        AuthLog.i("$how${signedInBase?.takeIf { !inPocket }?.let { " for $it" } ?: ""}")
        ensureDashboards()
        ensureHomeName()
    }

    /** The list was cleared and the sign-in stays: asks for it again. */
    fun dashboardsAgain() { dashboardsFetchedFor.set(null); ensureDashboards() }

    /**
     * Best-effort background fetch of Lovelace dashboards when the panel is signed in and no list has been
     * reported in this process yet (e.g. before the dashboard frontend finishes booting). Runs at most once per sign-in.
     */
    fun ensureDashboards() {
        val home = home() // before its sign-in: a home that opens in between gets no other's token
        val auth = stored ?: return
        if (Dashboards.latest != null || clock() < dashboardsRetryAfter) return
        val prev = dashboardsFetchedFor.get()
        if (prev == auth || !dashboardsFetchedFor.compareAndSet(prev, auth)) return
        accessToken(force = false, home) { a ->
            if (dashboardsFetchedFor.get() != auth) return@accessToken
            val ok = a as? Access.Ok ?: run {
                dashboardsRetryAfter = clock() + DASHBOARDS_RETRY_MS
                dashboardsFetchedFor.compareAndSet(auth, null)
                return@accessToken
            }
            fetchDashboards(auth, ok, waitMs = 0L, home)
        }
    }

    /** Pocket: asks the open home's Home Assistant for its name and addresses, and keeps them. Once per process and home. */
    fun ensureHomeName() {
        val home = home() ?: return
        val auth = prefs.homes?.run { get(home)?.let(::signInNow) } ?: return // where the token goes
        if (named.put(home, auth.refreshToken) == auth.refreshToken) return
        accessToken(force = false, home) { a ->
            Thread({
                val ok = (a as? Access.Ok)?.takeIf { stillFor(it, auth.haBase, home) }
                val facts = ok?.let { (homeFactsClient ?: dashboardGateway(it)::homeFacts)(auth.haBase, it.accessToken) }
                if (facts == null) named.remove(home, auth.refreshToken) else {
                    heard[home] = auth.refreshToken
                    // Under one lock with the check: a sign-in that replaced this one hears nothing of what this one was told.
                    if (synchronized(homeLock) { signedInAs(home, auth) && prefs.homes?.change(home, facts::learntBy) == true }) checkOther(home, auth, ok)
                }
                main.post { askedListeners.forEach { runCatching(it) } }
            }, "ha-home-name").apply { isDaemon = true }.start()
        }
    }

    /** The homes asked for their name in this process ([ensureHomeName]), each with the sign-in it was asked with. */
    private val named = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** The ones that have answered. */
    private val heard = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Whether the home [home]'s Home Assistant has said in this process what it knows of itself. */
    fun heardFrom(home: String): Boolean = prefs.homes?.signIn(home)?.let { heard[home] == it.refreshToken } == true

    private val askedListeners = CopyOnWriteArrayList<() -> Unit>()

    /** Hears on the main thread each time a home was asked about itself, also when nothing was new. */
    fun addAskedListener(l: () -> Unit) { askedListeners += l }
    fun removeAskedListener(l: () -> Unit) { askedListeners -= l }

    /** As [ensureHomeName] for [home], also when it was asked before: someone looks at it, or what they typed is gone. */
    fun askAgain(home: String) { named -= home; ensureHomeName() }

    private fun signedInAs(home: String, auth: StoredAuth) = prefs.homes?.signIn(home)?.refreshToken == auth.refreshToken

    /**
     * Each alternate must answer for this same home. Check a local HTTP address only on a familiar network.
     * Recheck the exact route before saving, as it may have been edited or removed during the request.
     */
    private fun checkOther(home: String, auth: StoredAuth, ok: Access.Ok) {
        val homes = prefs.homes ?: return
        val h = homes.get(home) ?: return
        val net = HomeNetwork.now(app ?: return)
        for (route in h.routes) {
            val primary = route.url == h.base
            val url = if (primary) homes.reach(h) ?: continue else route.url
            if (url == auth.haBase || primary && route.where != Where.AT_HOME) continue
            val local = route.where == Where.AT_HOME && url.startsWith("http://")
            fun permitted(now: Home) = now.base == h.base && route in now.routes &&
                HomeReach.mayVerify(now, route, url, HomeReach.seen(now, net))
            if (!permitted(h)) continue
            fun current() = signedInAs(home, auth) && homes.get(home)?.let(::permitted) == true
            if (!current() || !stillOn(net) || !stillFor(ok, auth.haBase, home)) return
            val same = when (compare(auth, auth.haBase, { ok }, route.where, listOf(url), clock() + CHECK_MS, net, going = ::current)) {
                is Checked.Same -> true
                is Checked.NoAnswer, is Checked.CantAsk -> continue
                else -> if (local) continue else false
            }
            synchronized(homeLock) {
                if (!current() || !stillOn(net)) return
                if (!primary) homes.change(home) { now ->
                    if (!permitted(now)) return@change now
                    val keep = same || route.address.source != HomeFacts.SOURCE
                    now.replaceRoute(route, if (keep) route.checked(same) else null)
                }
                if (same && local) learnt(home, url, net, byLink = auth.haBase.startsWith("https://"))
            }
        }
    }

    /** The home and the connection on which [lookAround] asked last. */
    @Volatile private var lookedOn: Pair<String, Long>? = null

    /** Hears on the main thread that the open home may be here: only someone who is there can say so ([imHome]). True once they were asked. */
    @Volatile var mayBeHere: ((home: String, on: HomeNetwork) -> Boolean)? = null

    /**
     * Pocket: the open home is reached at its address for outside, on a Wi-Fi or a cable. If that looks like its own, its Home
     * Assistant says over that address whether it is ([checkOther]). If not, and some Home Assistant answers at the home's own
     * address, someone is asked ([mayBeHere]), once for each network. Once for each time the phone comes there.
     */
    fun lookAround() {
        val context = app ?: return
        val net = HomeNetwork.now(context)
        val homes = prefs.homes ?: return
        val h = homes.current ?: return
        val here = h.id to net.which
        val inside = h.routes.filter { it.where == Where.AT_HOME && it.url.startsWith("http://") }
        if (inside.isEmpty()) return
        if (!net.local || net.portal || lookedOn == here) return
        if (HomeReach.localAddresses(h, homes.reach(h)).any { HomeReach.sure(h, HomeReach.seen(h, net), it) }) return
        if ((homes.way(h) as? HomeReach.Way.At)?.home != false) return
        val auth = homes.signInNow(h) ?: return
        lookedOn = here
        if (HomeReach.looks(h, HomeReach.seen(h, net))) return accessToken(force = false, h.id) { a ->
            val ok = a as? Access.Ok ?: run { lookedOn = null; return@accessToken }
            Thread({ checkOther(h.id, auth, ok) }, "ha-home-here").apply { isDaemon = true }.start()
        }
        val look = net.look ?: return
        if (net.vpn || look in h.askedOn) return
        Thread({
            // Only ask for a public manifest, until one of the local addresses answers.
            val found = inside.any { route ->
                if (!stillOn(net) || !stillHome(h.id)) return@Thread
                if (homes.get(h.id)?.routes?.contains(route) != true) return@any false
                val (status, body) = http.getWithin(route.url + "/manifest.json", 32 * 1024, EACH_MS)
                HaUrls.looksLikeHaManifest(status, body)
            }
            if (found && stillOn(net) && stillHome(h.id)) {
                main.post { if (mayBeHere?.invoke(h.id, net) == true) homes.change(h.id) { it.copy(askedOn = (listOf(look) + it.askedOn).take(ASKED_MOST)) } }
            }
        }, "ha-home-here").apply { isDaemon = true }.start()
    }

    /** Asks Home Assistant what it says of itself; replaceable in tests. */
    @Volatile internal var homeFactsClient: ((base: String, token: String) -> HomeFacts?)? = null

    /** Asks Home Assistant for what tells it from others ([HomeProof]); replaceable in tests. */
    @Volatile internal var homeProofClient: ((base: String, token: String) -> HomeProof?)? = null

    /** What came of asking at an address someone typed for a home they have ([checkAddress]). */
    sealed interface Checked {
        /** The same Home Assistant answers at [url]. */
        data class Same(val url: String) : Checked
        /** One that isn't the home's. */
        data object Another : Checked
        data object NoAnswer : Checked
        /** The account may only be used on the home's own network. */
        data object HomeOnly : Checked
        /** The same one at [url], which takes this sign-in only at [host], where it was made ([HomeFacts.boundTo]). */
        data class Bound(val url: String, val host: String) : Checked
        /** A Home Assistant answers at [url], and the home's own doesn't where the app has it: nothing to tell it by. */
        data class CantAsk(val url: String) : Checked
    }

    /**
     * Pocket: whether the open home [id]'s Home Assistant answers at one of [urls], the first that does, as its address
     * [where]. No sign-in goes there, whoever it is ([HomeProof]). [done] runs once, on the main thread, and not after what
     * this returns was called: someone went back.
     */
    fun checkAddress(id: String, where: Where, urls: List<String>, done: (Checked) -> Unit): () -> Unit =
        verifyAddress(id, where, urls, editing = true, done)

    /** Before giving up a working page, have its own Home Assistant identify the replacement. */
    internal fun checkReplacement(id: String, at: HomeReach.Way.At, done: (Boolean) -> Unit): () -> Unit =
        verifyAddress(id, if (at.home) Where.AT_HOME else Where.AWAY, listOf(at.url), editing = false) { done(it is Checked.Same) }

    private fun verifyAddress(id: String, where: Where, urls: List<String>, editing: Boolean, done: (Checked) -> Unit): () -> Unit {
        val over = AtomicBoolean()
        val end = clock() + CHECK_MS
        fun say(c: Checked, proof: Answered? = null) {
            if (!over.compareAndSet(false, true)) return
            if (editing) answered = proof
            done(c)
        }
        val late = Runnable { say(Checked.NoAnswer) }
        main.postDelayed(late, CHECK_MS)
        apart {
            val net = here()
            val homes = prefs.homes
            val auth = homes?.signIn(id)
            val base = homes?.run { get(id)?.let(::signInNow) }?.haBase ?: auth?.haBase
            val found = if (auth == null || base == null || net == null) Checked.NoAnswer else runCatching {
                compare(auth, base, { token(id, end) }, where, urls, end, net, manifestSeen = !editing) {
                    !over.get() && signedInAs(id, auth) && (editing || homes.get(id)?.let { h ->
                        HomeReach.mayCarry(h, urls.single(), HomeReach.seen(h, net), homes.reach(h))
                    } == true)
                }
            }.getOrElse { Checked.NoAnswer }
            val proof = if (found is Checked.Same && net != null && stillOn(net)) {
                Answered(id, found.url, net, byLink = base?.startsWith("https://") == true)
            } else null
            main.post {
                main.removeCallbacks(late)
                if (found is Checked.Same && (proof == null || auth == null || !signedInAs(id, auth) || !stillOn(proof.net))) {
                    say(Checked.NoAnswer)
                } else say(found, proof)
            }
        }
        return { over.set(true); main.removeCallbacks(late) }
    }

    /** The home, the address and the connection where [checkAddress] last found the home's own Home Assistant. */
    private class Answered(val home: String, val url: String, val net: HomeNetwork, val byLink: Boolean)
    @Volatile private var answered: Answered? = null

    /** An access token for the home [id] while it's the open one, by [end]. Blocks. */
    private fun token(id: String, end: Long): Access.Ok? {
        val got = LinkedBlockingQueue<Access>()
        accessToken(force = false, id) { got += it }
        return (got.poll((end - clock()).coerceAtLeast(0), TimeUnit.MILLISECONDS) as? Access.Ok)
    }

    /**
     * Which of [urls] is the Home Assistant that [base] is, signed in to as [auth]: it has to take the link that one made, and
     * say the same of itself. Whoever answers may also have passed both on from the real one ([HomeProof]). [going] is asked right before anything goes out. Blocks, until [end] at most.
     */
    private fun compare(
        auth: StoredAuth, base: String, token: () -> Access.Ok?, where: Where, urls: List<String>,
        end: Long, net: HomeNetwork, manifestSeen: Boolean = false, going: () -> Boolean,
    ): Checked {
        val context = app ?: return Checked.NoAnswer
        fun left() = (end - clock()).toInt()
        fun on() = left() > 0 && going() && stillOn(net)
        val there = if (manifestSeen) urls else urls.filter {
            if (!on()) return@filter false
            val (status, body) = http.getWithin("$it/manifest.json", 32 * 1024, minOf(left(), EACH_MS))
            HaUrls.looksLikeHaManifest(status, body)
        }
        if (there.isEmpty() || !on()) return Checked.NoAnswer
        val proof = token()?.takeIf { on() && stillFor(it, base) }?.let { (homeProofClient ?: dashboardGateway(it)::homeProof)(base, it.accessToken) } ?: return Checked.CantAsk(there.first())
        if (where == Where.AWAY && proof.localOnly) return Checked.HomeOnly
        var answered = false
        for (url in there) {
            if (!on()) return Checked.NoAnswer
            // The signed link is short-lived, but still lets its bearer read the home's configuration.
            val link = HomeConnection(context, url, net) { left() > 0 && going() }
            val (status, body) = http.on(link).getWithin(url + proof.path, 1024 * 1024, left())
            if (status == 200 && HomeProof.mark(body) == proof.mark) {
                val bound = HomeFacts.boundTo(auth.clientId)
                return if (bound == null || bound == url) Checked.Same(url) else Checked.Bound(url, TypedAddress.shown(bound))
            }
            if (status > 0) answered = true
        }
        return if (answered) Checked.Another else Checked.NoAnswer
    }

    /**
     * Pocket: the home [id]'s Home Assistant has another address now, [url], which [checkAddress] found to be the same one.
     * Its sign-in goes along, or [signIn] takes its place, which someone made there, [on] that network. As with [openHome], close the page first
     * when it's open. False when it couldn't be saved.
     */
    fun moveHome(
        id: String, url: String, signIn: StoredAuth? = null, where: Where? = null, plain: Boolean = false,
        on: HomeNetwork? = null, notify: Boolean = false, replace: String? = null, promote: Boolean = false,
    ): Boolean {
        var homeChange: HomeChange? = null
        var rotated = false
        var replaced: Triple<StoredAuth, HomeNetwork?, Home>? = null
        val moved = synchronized(homeLock) {
            val homes = prefs.homes ?: return false
            if (signIn != null) {
                val before = homes.get(id) ?: return false
                val (old, net) = toRevoke(homes, before)
                rotated = old != null && old.refreshToken != signIn.refreshToken
                if (old != null && old.revokeWhenReplacedBy(signIn, old.haBase)) replaced = Triple(old, net, before)
            }
            val ok = homes.move(id, url, HaDiscovery.SOURCE_MANUAL, signIn, where, plain, replace, promote)
            if (ok && signIn != null) homes.change(id) { it.copy(dashboards = "") }
            if (ok && home() == id) {
                homeChange = homeChangedLocked()
                if (signIn != null) knownRefreshToken = signIn.refreshToken
            }
            ok
        }
        homeChange?.let(::afterHomeChanged)
        if (moved) {
            if (signIn != null) signedInAt(id, url, on) else addressKept(id, url)
            replaced?.let { (old, net, before) -> revokeApart(old, net, before, "sign-in-replaced", movedTo = url) }
            // A replacement releases the open page even when the caller didn't request a refresh.
            if (homeChange != null && (notify || rotated)) notifyChanged()
            if (notify && homeChange != null) {
                ensureDashboards()
                ensureHomeName()
            }
        }
        return moved
    }

    /**
     * Pocket: opens the home [id]. From here the app's address, sign-in, dashboard, renderer and colors are that home's, and
     * what the last one still had on its way (a token refresh, its list of dashboards) is dropped as it comes back. On the
     * main thread, and close the last home's page first: a page is one home's. False when there's no such home, or it
     * couldn't be saved. A home added when there's no other is current at once, and still has to be opened.
     */
    fun openHome(id: String): Boolean {
        var homeChange: HomeChange? = null
        val opened = synchronized(homeLock) {
            val homes = prefs.homes ?: return false
            val ok = homes.open(id)
            if (ok) homeChange = homeChangedLocked()
            ok
        }
        if (opened) homeChange?.let(::afterHomeChanged)
        return opened
    }

    /**
     * Pocket: removes the home [id], its sign-in included, which is revoked at its own Home Assistant, best effort. If it was
     * open, another one is then, if there is one: as with [openHome], close its page first. False when it couldn't be saved.
     */
    fun removeHome(id: String): Boolean {
        var homeChange: HomeChange? = null
        val ended = synchronized(homeLock) {
            val homes = prefs.homes ?: return false
            val home = homes.get(id) ?: return true
            val (auth, on) = toRevoke(homes, home)
            val open = homes.current?.id == id
            if (!homes.remove(id)) return false
            prefs.forgetNameInHome()
            if (open) homeChange = homeChangedLocked()
            auth?.let { Triple(it, on, home) }
        }
        homeChange?.let(::afterHomeChanged)
        ended?.let { (auth, on, home) -> revokeApart(auth, on, home, "home-removed") }
        return true
    }

    /**
     * Home Assistant refused this sign-in, or the panel exhausted its dashboard auth retries. The sign-in stays stored,
     * the screen shows "Not allowed" (with optional reason description), and retries are capped. Cleared on a
     * successful token refresh, sign-in change, sign-out, or home switch.
     */
    @Volatile var accessDenied: String? = null
        private set
    private val deniedListeners = CopyOnWriteArrayList<(String?) -> Unit>()

    /** Hears on the main thread when [accessDenied] changes (`null` once cleared). */
    fun addDeniedListener(l: (String?) -> Unit) { deniedListeners += l }
    fun removeDeniedListener(l: (String?) -> Unit) { deniedListeners -= l }

    private fun clearDeniedLocked(): Boolean {
        val was = accessDenied != null
        accessDenied = null
        return was
    }

    private fun sayDenied() {
        postMain {
            val reason = accessDenied
            deniedListeners.forEach { runCatching { it(reason) } }
        }
    }

    /** Collapses whitespace and ISO control characters into single spaces and trims to [DENIED_REASON_MAX_CHARS] UTF-16 chars on a Unicode code-point boundary. */
    internal fun sanitizeDeniedReason(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val sb = StringBuilder(minOf(raw.length, DENIED_REASON_MAX_CHARS))
        var pendingSpace = false
        var i = 0
        while (i < raw.length) {
            val cp = raw.codePointAt(i)
            val n = Character.charCount(cp)
            i += n
            if (Character.isWhitespace(cp) || Character.isISOControl(cp)) {
                if (sb.isNotEmpty()) pendingSpace = true
            } else {
                val spaceCost = if (pendingSpace) 1 else 0
                if (sb.length + spaceCost + n > DENIED_REASON_MAX_CHARS) break
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.appendCodePoint(cp)
            }
        }
        return sb.toString()
    }

    fun deniedTitle(): String = T("auth.denied.title")
    fun deniedMessage(reason: String?): String {
        val clean = sanitizeDeniedReason(reason)
        return when (clean.replace(' ', '_')) {
            "" -> T("auth.denied.body")
            // Home Assistant says these in English whatever its language (homeassistant/components/http/auth.py).
            "User_is_not_active" -> T("auth.denied.inactive")
            "User_is_local_only", "User_cannot_authenticate_remotely" -> T("auth.denied.local")
            else -> T("auth.denied.reason", "reason" to clean)
        }
    }
    fun deniedRetry(): String = T("auth.denied.retry")
    fun deniedSwitchAccount(): String = T("auth.denied.switch_account")

    private class HomeChange(val wasRefused: Boolean, val wasDenied: Boolean)

    /**
     * Pocket: whoever answers at the open home's `http` address refused its sign-in. Either that's another house's Home
     * Assistant, or the sign-in is over: only the person knows ([signInAgain]). Until a token is given again, or another
     * home opens.
     */
    val homeRefused: Boolean get() = refused != null
    @Volatile private var refused: Long? = null
    private val refusedListeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

    /** Hears on the main thread when [homeRefused] changes. */
    fun addRefusedListener(l: (Boolean) -> Unit) { refusedListeners += l }
    fun removeRefusedListener(l: (Boolean) -> Unit) { refusedListeners -= l }

    /** Home Assistant refused [home]'s sign-in, or took it. [epoch]: the one it was asked about, which another may have replaced. */
    private fun refusedNow(home: String, now: Boolean, epoch: Long, url: String) {
        val changed = synchronized(homeLock) {
            if (!stillHome(home) || cache.generation() != epoch || takenOut(home, url)) return
            val before = refused != null
            refused = if (now) clock() else null
            // Else it would answer for up to half an hour: nobody would hear that the sign-in works again, and a stranger
            // would get this home's token once more.
            if (now) cache.drop()
            before != now
        }
        if (changed) sayRefused()
    }

    private var retryAfter = 0L
    private var authFailures = 0
    private var serverBackoffMs = 0L
    private var backoffCode: String? = null
    private var lastWakeRetryAt = Long.MIN_VALUE
    private var wakeRetryAllowed = false
    /** A tap on "Try again" whose request hasn't gone out yet, with the home and the sign-in it was for. */
    private var manualRetry: Tap? = null
    private data class Tap(val home: String?, val epoch: Long)
    /** When the last try that someone asked for ended. */
    private var manualRetryEnded: Long? = null
    /** The request that's under way. One that an earlier home left behind isn't this any more, and ends nothing here. */
    private var refreshing: Any? = null
    /** Coalesces concurrent callers for the same home, sign-in epoch, address and network onto one live `/auth/token` POST. */
    private class PendingRefresh(
        val home: String?, val epoch: Long, val auth: StoredAuth, val net: HomeNetwork?, val waiters: MutableList<(Access) -> Unit>,
    )
    private var inFlight: PendingRefresh? = null

    /** One continuous denial. A successful refresh ends it even if the same sign-in is denied again. */
    private class PanelDenial(val epoch: Long, val base: String) {
        var sawForbidden = false
        var nextManifestRetry = 0L
    }
    @Volatile private var panelDenial: PanelDenial? = null

    /** Manage's authenticated Reload dashboard is the Try again button on a panel without touch. */
    internal fun reloadDeniedPanel(): Boolean = synchronized(homeLock) {
        val denial = panelDenial ?: return@synchronized false
        if (prefs.pocket || prefs.haBase != denial.base) return@synchronized false
        if (retryNow()) accessToken(true, null, denial, fromManifest = false) {}
        true
    }

    /** Watch the panel's existing public GET, even asleep. A restart can fit between two checks. */
    internal fun panelManifest(base: String): ((HomeAssistantReach.Answer) -> Unit)? {
        val denial = panelDenial?.takeIf { it.base == base } ?: return null
        return { answer ->
            synchronized(homeLock) {
                if (panelDenial !== denial || prefs.pocket || prefs.haBase != base) return@synchronized
                when (answer) {
                    HomeAssistantReach.Answer.FORBIDDEN -> denial.sawForbidden = true
                    HomeAssistantReach.Answer.MANIFEST -> if (refreshing == null && denial.canRetryManifestLocked(clock())) {
                        accessToken(true, null, denial, fromManifest = true) {}
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun PanelDenial.canRetryManifestLocked(now: Long) =
        sawForbidden && now >= nextManifestRetry && manualRetry == null && wakeRetryDueLocked(now)

    /** Check again on the auth thread. Only an actual wake retry spends the 403 and starts the daily limit. */
    private fun PanelDenial.allowRetryLocked(auth: StoredAuth, fromManifest: Boolean, now: Long): Boolean {
        if (auth.haBase != base || auth.refreshToken != knownRefreshToken) return false
        if (!fromManifest) return manualRetry != null
        if (!canRetryManifestLocked(now)) return false
        sawForbidden = false
        nextManifestRetry = now + TimeUnit.DAYS.toMillis(1)
        wakeRetryAllowed = true
        return true
    }

    /** Remaining wait before the next automatic retry (`Long.MAX_VALUE` once the 3 automatic 4xx tries are exhausted). */
    internal fun nextRetryWaitMs(): Long = synchronized(homeLock) {
        when {
            retryAfter == Long.MAX_VALUE -> Long.MAX_VALUE
            retryAfter <= 0L -> 0L
            else -> (retryAfter - clock()).coerceAtLeast(0L)
        }
    }

    private fun recordAuthErrorLocked(code: String, automatic: Boolean, fallback: Boolean) {
        serverBackoffMs = 0L
        backoffCode = code
        if (!fallback) cache.drop()
        // Only automatic requests (and the initial error before any backoff) consume the 3 automatic tries:
        // explicit "Try again" taps and wake/network probes never eat the scheduled 5 min / 30 min / 2 h tries (#4789).
        if (automatic || authFailures == 0) {
            val wait = AUTH_ERROR_WAITS_MS.getOrNull(authFailures)
            authFailures++
            retryAfter = if (wait != null) clock() + wait else Long.MAX_VALUE
        } else if (retryAfter <= clock()) {
            // The wait ran out while the panel slept: this try stands in for the one that was due, or the next request goes out at once.
            retryAfter = clock() + AUTH_ERROR_WAITS_MS[(authFailures - 1).coerceAtMost(AUTH_ERROR_WAITS_MS.lastIndex)]
        }
    }

    private fun recordServerBackoffLocked(code: String, immediateCap: Boolean = false) {
        // Once all 3 automatic auth-error tries are exhausted, a manual/wake 5xx must not restart automatic polling.
        if (retryAfter == Long.MAX_VALUE) return
        val next = when {
            immediateCap -> SERVER_MAX_BACKOFF_MS
            serverBackoffMs == 0L -> SERVER_FIRST_BACKOFF_MS
            else -> (serverBackoffMs * 2).coerceAtMost(SERVER_MAX_BACKOFF_MS)
        }
        serverBackoffMs = next
        backoffCode = code
        retryAfter = maxOf(retryAfter, clock() + next)
    }

    private fun clearBackoffLocked() {
        panelDenial = null
        retryAfter = 0L
        authFailures = 0
        serverBackoffMs = 0L
        backoffCode = null
        lastWakeRetryAt = Long.MIN_VALUE
        wakeRetryAllowed = false
        manualRetry = null
        manualRetryEnded = null
        refreshing = null
    }

    /** The sign-in that was refused is over, or another one is open. Under [homeLock]; caller calls [sayRefused] outside it. */
    private fun clearRefusedLocked(): Boolean {
        val was = refused != null
        refused = null
        return was
    }

    private fun sayRefused() { postMain { refusedListeners.forEach { runCatching { it(homeRefused) } } } }

    /**
     * Someone is looking at the app again or tapped "Try now": retries a refused home or 5xx/proxy wait
     * immediately, and allows a 4xx auth-error retry at most once per [WAKE_RETRY_MIN_MS] (10 min).
     */
    fun lookAgain() = synchronized(homeLock) {
        val now = clock()
        if (refused != null) refused = now - REFUSED_WAIT_MS
        allowBackoffRetryLocked(now)
    }

    /**
     * The network changed (e.g. phone returned to local Wi-Fi): clears any short server backoff and allows a 4xx
     * auth-error retry within [WAKE_RETRY_MIN_MS]. Leaves a Pocket refused-home wait ([refused]) alone — only
     * [lookAgain] shortens that so returning from settings or a transient network event doesn't re-ask a refused home.
     */
    fun onNetworkChanged() = synchronized(homeLock) {
        allowBackoffRetryLocked(clock())
    }

    private fun allowBackoffRetryLocked(now: Long) {
        if (serverBackoffMs > 0L && authFailures == 0) {
            serverBackoffMs = 0L
            retryAfter = 0L
            backoffCode = null
        }
        if (wakeRetryDueLocked(now)) wakeRetryAllowed = true
    }

    private fun wakeRetryDueLocked(now: Long) =
        authFailures > 0 && (lastWakeRetryAt == Long.MIN_VALUE || now - lastWakeRetryAt >= WAKE_RETRY_MIN_MS)

    /**
     * Explicit user button press ("Try again"): one request for one press, as each counts toward Home Assistant's IP ban.
     * Not while one is running or due, or has only just ended: that's the same press twice.
     */
    fun retryNow(): Boolean = synchronized(homeLock) {
        if (refreshing != null || manualRetry != null || manualRetryEnded?.let { clock() - it in 0 until MANUAL_RETRY_GAP_MS } == true) return@synchronized false
        manualRetry = Tap(home(), signInGeneration)
        true
    }

    /**
     * Someone says that it's the right house: the refused sign-in goes, and Home Assistant's login page comes up. [failed]
     * runs on the main thread when the sign-in couldn't be deleted (the key store is down).
     */
    fun signInAgain(failed: () -> Unit = {}) {
        val home = home() ?: return
        apart {
            if (!homeRefused) return@apart
            val homes = prefs.homes
            val auth = homes?.signIn(home)
            if (!(if (auth == null) homes?.signInsReadable == true else clearHome(home, auth) == true)) main.post(failed)
        }
    }

    /** Under [homeLock]: another home is open, and nothing here is about the last one any more. Caller runs [afterHomeChanged] outside [homeLock]. */
    private fun homeChangedLocked(): HomeChange {
        val wasRefused = clearRefusedLocked()
        val wasDenied = clearDeniedLocked()
        clearBackoffLocked()
        HomeReach.reset()
        cache.clear()
        HaPageData.space = prefs.homeSpace
        knownRefreshToken = null // read again with the next token; no warm start goes, each is under its own sign-in
        dashboardsFetchedFor.set(null)
        dashboardsRetryAfter = 0L
        Dashboards.clear()
        // The last home may be out of reach, and its request then has the thread until it times out: this one doesn't wait.
        inFlight = null
        exec.shutdown()
        exec = authThread()
        return HomeChange(wasRefused, wasDenied)
    }

    /** Outside [homeLock]: clears compatibility cache and posts any refused/denied state changes. */
    private fun afterHomeChanged(c: HomeChange) {
        DashboardCompatibility.clear()
        if (c.wasRefused) sayRefused()
        if (c.wasDenied) sayDenied()
    }

    /** [home]'s sign-in at its chosen address, and the network it may go over: null where it may not go now ([HomeReach]), and then nobody is told. */
    private fun toRevoke(homes: Homes, home: Home): Pair<StoredAuth?, HomeNetwork?> {
        val context = app ?: return homes.signIn(home.id) to null
        val net = HomeNetwork.now(context)
        val url = (HomeReach.look(context, homes, home, net) as? HomeReach.Way.At)?.url
        val auth = homes.signInAt(home, url)
        return auth to net.takeIf { url != null && auth?.isFor(url) == true && HomeReach.mayCarry(home, url, HomeReach.seen(home, it), homes.reach(home)) }
    }

    /**
     * Check the destination just before sending. Even a panel can change addresses while a request waits.
     * In Pocket the network must still allow that address too. On a panel the sign-in must still be the one it's for.
     */
    internal fun stillFor(a: Access.Ok, base: String?, home: String? = home()): Boolean =
        FrontendUrls.sameOrigin(a.base, base) && (if (home == null) a.signIn == cache.generation() && !prefs.signInEnded else prefs.homes?.get(home)?.let { mayCarry(it, a.base) } == true)

    private fun mayCarry(home: Home, url: String) = prefs.homes?.let { homes ->
        app?.let { HomeReach.allowed(it, homes, home, url) }
    } == true

    /** Revokes the sign-in of [home], which the app has let go of already, on a thread of its own: [home] is as it was, and may be gone. If it's still there, what was heard of its address since counts too. */
    private fun revokeApart(auth: StoredAuth, on: HomeNetwork?, home: Home, reason: String, movedTo: String? = null) {
        val context = app
        if (on == null || context == null) return notRevoked(reason)
        val homes = prefs.homes
        apart {
            val request = HomeTokens(context, http, homes, home, on) {
                val current = homes?.get(home.id)
                // A move replaced the trusted addresses. Only the old ones can carry this sign-in.
                when {
                    current == null -> home
                    movedTo == null -> current
                    current.base != movedTo || HomeReach.seen(current, on).stranger -> null
                    else -> home
                }
            }
            val confirmed = runCatching { request.revoke(auth) }.getOrDefault(false)
            AuthLog.i("Signed out ($reason); revoke ${if (confirmed) "confirmed" else "not confirmed"}")
        }
    }

    /** Off the auth thread, where a request to a home that's out of reach may hold everything up: someone tapped, and waits. */
    private fun apart(block: () -> Unit) = Thread(block, "ha-home").apply { isDaemon = true }.start()

    private fun revoke(auth: StoredAuth, reason: String): Boolean =
        tokens.revoke(auth).also { AuthLog.i("Signed out ($reason); revoke ${if (it) "confirmed" else "not confirmed"}") }

    private fun notRevoked(reason: String) = AuthLog.i("Signed out ($reason); Home Assistant moved, so no revoke sent")

    internal fun dashboardSession(): DashboardSession? {
        val epoch = signInGeneration
        if (!::prefs.isInitialized) return null
        val base = prefs.haBase ?: return null
        val auth = prefs.auth ?: return null
        if (!auth.isFor(base) || epoch != signInGeneration) return null
        return DashboardSession(auth, epoch)
    }

    // A fast scroll can replace several windows before the first socket answers. Keep only the newest waiting one.
    private val dashboardWorker by lazy {
        ThreadPoolExecutor(
            0, 1, 10L, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>(1),
            { task -> Thread(task, "ha-dashboard-checks").apply { isDaemon = true } },
            ThreadPoolExecutor.DiscardOldestPolicy(),
        )
    }

    internal fun checkDashboards(
        session: DashboardSession, paths: List<String>, planner: DashboardPlanner?,
        current: () -> Boolean, publish: (String, DashboardCheck) -> Unit,
    ) {
        val context = app ?: return
        val home = home()
        accessToken(force = false, home) { access ->
            if (access !is Access.Ok || access.signIn != session.epoch || !current()) return@accessToken
            dashboardWorker.execute {
                val origin = OAuth.origin(session.auth.haBase)?.takeIf { stillFor(access, it, home) } ?: return@execute
                dashboardGateway(access).checkDashboards(origin, access.accessToken, paths, HomeScreen.of(context, KioskPrefs(context).zoom), current, publish) { user, resources, config ->
                    planner?.openingView(context, origin, user, resources, config)
                }
            }
        }
    }

    /** Fetches [auth]'s dashboards on a daemon thread, waiting up to [waitMs] so immediate setup reads see them. */
    private fun fetchDashboards(auth: StoredAuth, a: Access.Ok, waitMs: Long, home: String?) {
        val t = Thread({
            val list = try {
                if (stillFor(a, auth.haBase, home)) (dashboardClient ?: dashboardGateway(a)::dashboards)(auth.haBase, a.accessToken) else null
            } catch (e: Throwable) {
                AuthLog.w("fetching Lovelace dashboards failed: ${e.message?.takeIf { !inPocket } ?: e.javaClass.simpleName}") // its words may name the host
                null
            } ?: run {
                dashboardsRetryAfter = clock() + DASHBOARDS_RETRY_MS
                dashboardsFetchedFor.compareAndSet(auth, null)
                return@Thread
            }
            val kept = synchronized(homeLock) {
                if (!::prefs.isInitialized || cache.generation() != a.signIn || prefs.auth != auth || !stillHome(home)) return@synchronized false
                prefs.dashboardsJson = DashboardOptions.toJson(list)
                Dashboards.setLatest(list)
                dashboardsRetryAfter = 0L
                true
            }
            if (!kept) return@Thread
            Dashboards.notifyIfCurrent(list)
            AuthLog.i("Fetched ${list.size} Lovelace dashboard(s)${if (inPocket) "" else " from ${auth.haBase}"}")
        }, "ha-dashboards").apply { isDaemon = true; start() }
        if (waitMs > 0L) runCatching { t.join(waitMs) }
    }

    /**
     * Gets an access token, cached until 60 s before `expires_in`. [force] skips the cache. [done] runs on the auth thread.
     * Only a 400 `invalid_grant` can end the sign-in. Pocket requires the home's own HTTPS address ([proves]).
     * A fallback can delay retries but cannot sign the home out or put the dashboard into [homeRefused].
     * If another home opens while the refresh runs, it never gets this home's token.
     */
    fun accessToken(force: Boolean, done: (Access) -> Unit) = accessToken(force, home(), null, false, preconnect = false, done)

    /** [accessToken] for the dashboard WebSocket: may pre-open TCP/TLS in parallel with a cold `/auth/token` refresh. */
    fun accessToken(force: Boolean, preconnect: Boolean, done: (Access) -> Unit) =
        accessToken(force, home(), null, false, preconnect = preconnect, done)

    /** Builds the approved [HomeConnection] for [base] on [net] (null on wall panels without Pocket homes). */
    private fun homeConnection(base: String, epoch: Long, owner: String?, net: HomeNetwork?): HomeConnection? {
        if (owner == null) return null
        val context = app ?: return null
        val on = net ?: return null
        return HomeConnection(context, base, on) {
            val homes = prefs.homes
            val h = homes?.get(owner)
            h != null && stillHome(owner) && cache.generation() == epoch && HomeReach.isIts(homes, h, base) &&
                HomeReach.mayCarry(h, base, HomeReach.seen(h, on), homes.reach(h))
        }
    }

    /** The use of a token has its own network decision, also when the token came from the cache. */
    private fun forUse(
        token: String,
        expiresIn: Long,
        epoch: Long,
        base: String,
        owner: String?,
        net: HomeNetwork?,
        preconnected: HomeConnection? = null,
    ): Access {
        if (owner == null) return Access.Ok(token, expiresIn, epoch, base)
        val connection = preconnected ?: homeConnection(base, epoch, owner, net) ?: return ANOTHER_HOME
        return Access.Ok(token, expiresIn, epoch, base, connection)
    }

    /** [accessToken] for the page of [home] ([KioskPrefs.homeId] as it opened): never another home's token. */
    internal fun accessToken(force: Boolean, asked: String?, done: (Access) -> Unit) =
        accessToken(force, asked, null, false, preconnect = false, done)

    private fun accessToken(
        force: Boolean,
        asked: String?,
        denial: PanelDenial?,
        fromManifest: Boolean,
        preconnect: Boolean = false,
        done: (Access) -> Unit,
    ) {
        val requested = signInGeneration
        val joined = synchronized(homeLock) {
            val active = inFlight
            val target = asked ?: home()
            if (denial == null && active != null && stillHome(asked) && active.home == target &&
                active.epoch == cache.generation() && (asked != null || active.epoch == requested) &&
                // The panel has another address since, or the phone is on another network: that answer isn't for them.
                active.auth.isFor(prefs.haBase) && stillOn(active.net) &&
                // Who has a token that still works needs none of this, and keeps it should the request fail.
                (force || cache.get() == null)
            ) {
                active.waiters += done
                true
            } else false
        }
        if (joined) return
        onAuthThread {
            var epoch = 0L
            var auth: StoredAuth? = null
            var owner: String? = null
            var net: HomeNetwork? = null
            var automatic = false
            var flight: PendingRefresh? = null
            var manual = false
            val mine = Any()
            // Nothing goes out for it after all, so a tap on "Try again" is answered, and the next one counts. Not one in another home.
            fun givenUp(why: Access) = why.also { if (force && !fromManifest && manualRetry == Tap(asked, requested)) manualRetry = null }
            val at = synchronized(homeLock) {
                if (!stillHome(asked)) return@synchronized givenUp(ANOTHER_HOME)
                // Read before the sign-in and the cache: a token is never labelled with a later sign-in than its own, and a
                // refresh caches its answer only while this is still the sign-in (putIf).
                epoch = cache.generation()
                // Panel requests have no home id. Never start one with a replacement sign-in's credentials.
                if (asked == null && epoch != requested) return@synchronized givenUp(Access.Failed("sign_in_changed", signedOut = false, signIn = requested))
                if (denial != null && (panelDenial !== denial || epoch != denial.epoch || accessDenied == null ||
                    prefs.pocket || prefs.haBase != denial.base)) return@synchronized givenUp(ANOTHER_HOME)
                val read = prefs.authState()
                val a = (read as? AuthRead.Present)?.auth
                auth = a
                // Asked for with no home while the key store was out: the sign-in may have moved to its home since.
                owner = asked ?: home()
                // Once, for what's allowed and for what's learnt from it: the phone may come to another network in between, and
                // an answer there would make the app sure of one that nobody asked about ([learnt]).
                net = app?.takeIf { owner != null }?.let(HomeNetwork::now)
                if (a != null && knownRefreshToken == null) knownRefreshToken = a.refreshToken
                when {
                    read is AuthRead.Unavailable -> Access.Failed("keystore_unavailable", signedOut = false, signIn = epoch)
                    a == null -> Access.Failed("not signed in", signedOut = true, signIn = epoch)
                    // Before the cache: a cached token must not go out either.
                    !a.isFor(prefs.haBase) -> Access.Failed("Home Assistant moved", signedOut = false, signIn = epoch)
                    // Nor to whoever has this address in another house, or on the way there.
                    owner?.let { prefs.homes?.get(it) }?.let { h ->
                        net?.let { HomeReach.mayCarry(h, a.haBase, HomeReach.seen(h, it), prefs.homes?.reach(h)) } != true
                    } == true -> Access.Failed("not_at_home", signedOut = false, signIn = epoch)
                    !force && cache.get() != null -> cache.get()?.let { forUse(it, cache.secondsLeft(), epoch, a.haBase, owner, net) }
                    // Not over and over to a Home Assistant that may be the other house's.
                    refused?.let { clock() - it < REFUSED_WAIT_MS } == true -> Access.Failed("invalid_grant", signedOut = false, signIn = epoch)
                    else -> {
                        val now = clock()
                        val trigger = when {
                            denial != null && !denial.allowRetryLocked(a, fromManifest, now) -> null
                            manualRetry != null -> { manualRetry = null; manual = true; false }
                            wakeRetryAllowed -> { wakeRetryAllowed = false; lastWakeRetryAt = now; false }
                            retryAfter > now -> null
                            else -> true
                        }
                        if (trigger == null) Access.Failed(backoffCode ?: "backoff", signedOut = false, signIn = epoch, deniedReason = accessDenied)
                        else {
                            automatic = trigger
                            refreshing = mine
                            flight = PendingRefresh(owner, epoch, a, net, mutableListOf(done)).also { inFlight = it }
                            null
                        }
                    }
                }.also { if (it != null && force && !fromManifest) manualRetry = null }
            }
            val signIn = auth
            val home = owner
            val activeFlight = flight
            if (at != null || signIn == null || activeFlight == null) { done(at ?: ANOTHER_HOME); return@onAuthThread }
            dev.glassworks.OpeningTime.mark("refresh")
            // Open the dashboard WebSocket's TCP/TLS connection in parallel with the cold `/auth/token` POST on Pocket
            // (real HTTP only, sending zero application bytes until auth succeeds and checkSocket passes).
            val preConnection = if (preconnect && home != null && http is UrlConnectionPoster) {
                homeConnection(signIn.haBase, epoch, home, net)?.also { it.startPreconnect() }
            } else null
            var preHandedOff = false
            val tried = runCatching {
                if (home == null) HomeTokens.Refresh(signIn, tokens.refresh(signIn)) else {
                    val homes = prefs.homes
                    val h = homes?.get(home)
                    val context = app
                    val on = net
                    if (h == null || context == null || on == null) null else HomeTokens(context, http, homes, h, on) {
                        homes.get(home)?.takeIf { stillHome(home) && cache.generation() == epoch }
                    }.refresh(signIn)
                }
            }
            val waiters = synchronized(homeLock) {
                if (refreshing === mine) {
                    refreshing = null
                    if (manual) manualRetryEnded = clock()
                }
                if (inFlight === activeFlight) inFlight = null
                ArrayList(activeFlight.waiters)
            }
            fun replyAll(answer: Access) {
                if (!preHandedOff) preConnection?.closePreconnected()
                // Each of them gets its answer, also when another one's code fails. That failure comes up after the last.
                val failures = waiters.mapNotNull { runCatching { it(answer) }.exceptionOrNull() }
                failures.firstOrNull()?.let { first -> failures.filter { it !== first }.forEach(first::addSuppressed); throw first }
            }
            // The request itself failed in a way nobody expects. That comes up, but not before everyone who waits has heard.
            tried.exceptionOrNull()?.let { e ->
                runCatching { replyAll(Access.Failed("network_error", signedOut = false, signIn = epoch)) }.exceptionOrNull()?.takeIf { it !== e }?.let(e::addSuppressed)
                throw e
            }
            val refresh = tried.getOrNull()
            dev.glassworks.OpeningTime.mark("refreshed")
            if (refresh == null) {
                val failure = synchronized(homeLock) {
                    when {
                        !stillHome(home) || (home != null && prefs.homes?.get(home) == null) -> ANOTHER_HOME
                        cache.generation() != epoch -> Access.Failed("sign_in_changed", signedOut = false, signIn = epoch)
                        else -> Access.Failed("not_at_home", signedOut = false, signIn = epoch)
                    }
                }
                replyAll(failure)
                return@onAuthThread
            }
            val issuer = refresh.at
            // A reply from an address used only for tokens says nothing about the dashboard's network.
            // Keep that address verified even on a denial so the next retry and sign-out stay on HTTPS.
            val atDashboard = issuer.haBase == signIn.haBase
            when (val r = refresh.result) {
                is TokenResult.Ok -> {
                    // A sign-in that replaced this one during the refresh keeps its own token in the cache, and this
                    // stale answer is never handed out (on a wall panel or in Pocket).
                    var here = false
                    var wasDenied = false
                    val kept = synchronized(homeLock) {
                        here = stillHome(home)
                        val ok = here && (home != null || !prefs.signInEnded) && cache.putIf(epoch, r.accessToken, r.expiresIn)
                        if (ok) {
                            clearBackoffLocked()
                            wasDenied = clearDeniedLocked()
                        }
                        ok
                    }
                    if (wasDenied) sayDenied()
                    if (kept && home != null) {
                        refusedNow(home, false, epoch, issuer.haBase)
                        if (atDashboard) learnt(home, issuer.haBase, net)
                    }
                    if (kept && home == null) askPerson(signIn, Access.Ok(r.accessToken, r.expiresIn, epoch, signIn.haBase))
                    replyAll(when {
                        !here -> ANOTHER_HOME
                        !kept -> Access.Failed("sign_in_changed", signedOut = false, signIn = epoch)
                        // The phone went somewhere else while Home Assistant answered.
                        home != null && (!stillOn(net) || prefs.homes?.get(home)?.let { mayCarry(it, signIn.haBase) } != true) -> Access.Failed("not_at_home", signedOut = false, signIn = epoch)
                        else -> {
                            preHandedOff = preConnection != null
                            forUse(r.accessToken, r.expiresIn, epoch, signIn.haBase, home, net, preConnection)
                        }
                    })
                }
                is TokenResult.Error -> {
                    AuthLog.w("token refresh failed: ${r.code} (${r.httpStatus})")
                    val (here, sameEpoch) = synchronized(homeLock) { stillHome(home) to (cache.generation() == epoch) }
                    if (here && !sameEpoch) {
                        replyAll(Access.Failed("sign_in_changed", signedOut = false, signIn = epoch))
                        return@onAuthThread
                    }
                    // HA Core TokenView._async_handle_refresh_token (2026.10.4, 2026.11.3, 2026.12.2):
                    // only 400 invalid_grant unambiguously means this refresh token is gone. Only 400, 401 and 403 are
                    // counted by HA's @log_invalid_auth toward ip_ban, so only those take the 3-try (5 min, 30 min, 2 h)
                    // road. Other 4xx (e.g. reverse-proxy 404 while HA is down, 408, 421, 429) use the short server cap.
                    val authError = r.isDenied || r.httpStatus == 400 || r.httpStatus == 401 || r.httpStatus == 403
                    // A backup may not know a token the dashboard still accepts, even when the backup
                    // is where the sign-in was made. Keep the retry limit without refusing the home.
                    val revoked = r.isRevoked && !refresh.fallback
                    if (!here && home != null) {
                        // Pocket switched to another home while this home's refresh was in flight: if its own HTTPS
                        // server revoked it (400 invalid_grant), clear only that background home's sign-in and never report signedOut for the open one.
                        if (revoked) clearHomeRefused(home, issuer, epoch, r.code, backgroundOnly = true)
                        replyAll(ANOTHER_HOME)
                    } else if (authError && home != null &&
                        (takenOut(home, issuer.haBase) || atDashboard && notThere(home, issuer, r.code))
                    ) {
                        replyAll(Access.Failed(r.code, signedOut = false, signIn = epoch))
                    } else if (revoked && home != null && !proves(home, issuer.haBase)) {
                        // Over http nothing proves who answered: a phone is also in other houses, where another Home
                        // Assistant has this address and never knew this sign-in. It stays for its own, and whoever is
                        // there says where they are ([homeRefused]).
                        refusedNow(home, true, epoch, issuer.haBase)
                        replyAll(Access.Failed(r.code, signedOut = false, signIn = epoch))
                    } else if (revoked) {
                        // 400 invalid_grant: decided atomically with the generation under homeLock so a late
                        // refusal never deletes a newer sign-in or stamps signedOut onto it.
                        if (home == null) {
                            val change = synchronized(homeLock) { changeAuthLocked(next = null, expectedEpoch = epoch) }
                            afterAuthChange(change)
                            if (!change.changed) replyAll(Access.Failed("sign_in_changed", signedOut = false, signIn = epoch))
                            else replyAll(Access.Failed(r.code, signedOut = true, signIn = change.epoch))
                        } else {
                            replyAll(clearHomeRefused(home, issuer, epoch, r.code, backgroundOnly = false))
                        }
                    } else if (authError) {
                        var deniedChanged = false
                        var deniedDesc: String? = null
                        synchronized(homeLock) {
                            if (stillHome(home) && cache.generation() == epoch) {
                                recordAuthErrorLocked(r.code, automatic, refresh.fallback)
                                // A backup can throttle this refresh, but only the dashboard can deny its own page.
                                // A proxy can spend the last try too. Offer Try again without displaying its text.
                                val panel = home == null && !prefs.pocket
                                if (atDashboard && (r.isDenied || panel && retryAfter == Long.MAX_VALUE)) {
                                    if (panel && panelDenial == null) panelDenial = PanelDenial(epoch, signIn.haBase)
                                    val reason = if (r.isDenied && (r.code == "access_denied" || r.code == "invalid_request")) sanitizeDeniedReason(r.description) else ""
                                    deniedChanged = accessDenied != reason
                                    accessDenied = reason
                                    deniedDesc = reason
                                }
                            }
                        }
                        if (deniedChanged) sayDenied()
                        replyAll(Access.Failed(r.code, signedOut = false, signIn = epoch, deniedReason = deniedDesc))
                    } else if (r.httpStatus > 0) {
                        // 5xx, proxy 4xx (404, 408, 421, 429), or unexpected 200 while HA restarts: short backoff
                        // capped at 30 s (429 waits 30 s at once).
                        synchronized(homeLock) {
                            if (stillHome(home) && cache.generation() == epoch) {
                                recordServerBackoffLocked(r.code, immediateCap = r.httpStatus == 429)
                            }
                        }
                        replyAll(Access.Failed(r.code, signedOut = false, signIn = epoch))
                    } else {
                        // No answer at all (network_error): no wait of ours, so the panel reconnects at the
                        // transport's own pace after a power cut.
                        replyAll(Access.Failed(r.code, signedOut = false, signIn = epoch))
                    }
                }
            }
        }
    }

    /**
     * Whether a refusal from [url] ends the home [home]'s sign-in. Over https the certificate says who answered. Only at the
     * address the home goes by: at another address the same Home Assistant may take a sign-in less gladly than where it was
     * made, and one that was taken out while its answer was on its way is nobody's to say so.
     */
    private fun proves(home: String, url: String): Boolean =
        url.startsWith("https://") && prefs.homes?.let { homes -> homes.get(home)?.let { h -> FrontendUrls.sameOrigin(url, h.base) || FrontendUrls.sameOrigin(url, homes.reach(h)) } } == true

    /** [url] was taken out of the home [home] while its answer was on its way. Whoever answers there says nothing of the home any more, nor is anyone asked about it. */
    private fun takenOut(home: String, url: String): Boolean =
        prefs.homes?.let { homes -> homes.get(home)?.let { h -> !homes.owns(h, url) } } == true

    /** The home [home]'s Home Assistant doesn't take this account, or a sign-in made elsewhere, at an alternate address: that one is out of use. Not for [signIn] once it was replaced: the new one may be taken there. */
    private fun notThere(home: String, signIn: StoredAuth, code: String): Boolean = synchronized(homeLock) {
        if (code == "invalid_grant" || !signedInAs(home, signIn)) return false
        val homes = prefs.homes ?: return false
        var out = false
        homes.change(home) { h ->
            val route = h.alternatives.firstOrNull { FrontendUrls.sameOrigin(signIn.haBase, it.url) } ?: return@change h
            out = true
            h.replaceRoute(route, route.checked(false))
        } && out
    }

    /** The network the phone is on, for [signedInAt] and [imHome] later; null on a wall panel, which has one address. */
    internal fun here(): HomeNetwork? = app?.takeIf { prefs.homes != null }?.let(HomeNetwork::now)

    /** Pocket trades the code on the network where the login page was allowed. A wall panel has none. */
    internal fun loginConnection(url: String, on: HomeNetwork): HomeConnection? =
        app?.let { context -> OAuth.origin(url)?.let { HomeConnection(context, it, on) } }

    /** Still on the network that [then] was. Else nothing goes to an http address that was good there. */
    internal fun stillOn(then: HomeNetwork?): Boolean = then == null || app?.let { HomeNetwork.now(it) == then } == true

    /**
     * Pocket: someone signed in to the home [home] at [url] while the phone was [on] that network. If that's its address at
     * home, that network is its own, wherever they finish it.
     */
    internal fun signedInAt(home: String, url: String, on: HomeNetwork?) {
        val homes = prefs.homes ?: return
        val h = homes.get(home) ?: return
        if (on != null && isInside(homes, h, url)) homes.change(home) { HomeReach.learnt(it, HomeReach.seen(it, on)) }
    }

    private fun isInside(homes: Homes, h: Home, url: String): Boolean =
        HomeReach.localAddresses(h, homes.reach(h)).any { FrontendUrls.sameOrigin(url, it) }

    /**
     * Pocket: someone gave the home [home] the address [url], and its Home Assistant answered there. That says where the
     * phone is only if it's still on the connection where that was, and this looks like the home's network already: else
     * [lookAround] asks.
     */
    internal fun addressKept(home: String, url: String) {
        val net = HomeNetwork.now(app ?: return)
        val proof = answered
        val h = prefs.homes?.get(home)
        if (h != null && proof?.home == home && proof.url == url && proof.net == net) {
            val seen = HomeReach.seen(h, net)
            if (HomeReach.looks(h, seen) || HomeReach.sure(h, seen, url)) {
                // Saving an address isn't confirmation of the Wi-Fi, even when editing it from the local page.
                learnt(home, url, net, byLink = proof.byLink || h.byLink && h.sure == net.which)
                return
            }
        }
        lookedOn = null
        if (home() == home) lookAround()
    }

    /**
     * The home [home]'s sign-in worked at [url] on [net]: at its address at home, that's a network of its own. If the phone
     * went somewhere else meanwhile, nobody knows on which of the two. Then the home is only one that was signed in to, and
     * the network the phone is on now isn't taken for its own ([HomeReach.known]).
     */
    private fun learnt(home: String, url: String, net: HomeNetwork?, byLink: Boolean = false) {
        val homes = prefs.homes ?: return
        val h = homes.get(home) ?: return
        if (net == null || h.vpnHome && net.vpn || !isInside(homes, h, url)) return
        val now = HomeNetwork.now(app ?: return)
        if (net == now) homes.change(home) { HomeReach.learnt(it, HomeReach.seen(it, net), byLink = byLink) } else if (net.which != now.which && h.networks.isEmpty()) homes.change(home, HomeReach::known)
    }

    /**
     * Pocket: someone says that they're at the open home, [on] the network they were asked about. It's one of the home's own
     * from here on. False when the phone is on another one by now, or it couldn't be saved.
     */
    fun imHome(on: HomeNetwork): Boolean {
        val home = home() ?: return false
        // Whatever was announced there is no longer what the home is known by: another Home Assistant may be set up at its address.
        if (!on.local || !stillOn(on) || prefs.homes?.change(home) { HomeReach.learnt(it, on).let { h -> h.copy(haId = null, stranger = null, address = h.address?.copy(id = null)) } } != true) return false
        HomeReach.thisIsIt(home)
        lookedOn = null // its Home Assistant may still have to say that the address there is its own
        return true
    }

    /** Pocket: someone says that the phone's VPN leads to the open home. */
    fun vpnLeadsHome(): Boolean = home()?.let { prefs.homes?.change(it) { h -> h.copy(vpnHome = true) } } == true

    /**
     * Signs out. On a wall panel the sign-in is gone as this returns, for good, whatever ends the app then, and the page with it.
     * Home Assistant is asked to end it after that, which can take a while: what's still to do there is kept meanwhile
     * ([KioskPrefs.endingSignIns]), and the next start goes on with it ([finishSignOuts]).
     *
     * [done] on the auth thread, with false when the sign-in couldn't be deleted (the key store is down: it stays), or somebody has
     * signed in since. Before it [leftThere], on a panel, when Home Assistant didn't confirm: out of reach, or moved.
     */
    fun signOut(reason: String, leftThere: () -> Unit = {}, done: (signedOut: Boolean) -> Unit = {}) {
        val home = home()
        if (home != null) return signOutOf(home, reason, done)
        val change = synchronized(homeLock) {
            changeAuthLocked(next = null, deliberate = true, ending = true).also { c ->
                val auth = c.old?.takeIf { c.cleared }
                if (auth != null) { inHand += auth.refreshToken; endLentLocked(auth) }
                // In the same step, so that one tapped after this one is answered after it.
                onAuthThread {
                    if (auth != null && !end(auth, reason)) leftThere()
                    if (auth != null) synchronized(homeLock) { settleLocked(auth) }
                    val noAuthLeft = runCatching { prefs.authState() }.getOrElse { AuthRead.Unavailable } is AuthRead.Absent
                    done(!c.notSaved && noAuthLeft)
                }
            }
        }
        afterAuthChange(change)
    }

    /** The sign-ins [signOut] is at work on, or [finishSignOuts]: nobody else takes them up. Under [homeLock]. */
    private val inHand = HashSet<String>()

    /** Those whose home in Pocket still has the sign-in, which couldn't be saved. Under [homeLock]. */
    private val lentLeft = HashSet<String>()

    /** Pocket gave the panel [auth]: someone who signs out here is signed out there too. */
    private fun endLentLocked(auth: StoredAuth) {
        if (HomesMove.signedOutAsPanel(prefs, auth)) lentLeft -= auth.refreshToken else lentLeft += auth.refreshToken
    }

    /** Tokens for which [canRevoke] already logged that Home Assistant moved / changed address. Under [homeLock]. */
    private val movedLogged = HashSet<String>()

    /** Monotonic time of the first `invalid_grant` proof for each `keepAsking` entry (in-memory only). Under [homeLock]. */
    private val keepProvedAt = HashMap<String, Long>()

    /** The panel is where [auth] is from, and nobody knows of another Home Assistant there than [haId], null for one nobody knew. */
    private fun isAtHome(auth: StoredAuth, haId: String?) = auth.isFor(prefs.haBase) && !prefs.placeEnded && (haId == null || haId == prefs.haUrlId)

    /** Checks that [auth] still belongs to the panel's current Home Assistant; logs once per token if not. */
    private fun canRevoke(auth: StoredAuth, reason: String): Boolean {
        val kept = prefs.endingSignIns()?.firstOrNull { it.auth == auth }
        if (!isAtHome(auth, kept?.haId)) {
            val first = synchronized(homeLock) { movedLogged.add(auth.refreshToken) }
            if (first) notRevoked(reason)
            return false
        }
        synchronized(homeLock) { movedLogged -= auth.refreshToken }
        return true
    }

    /** Asks Home Assistant to end [auth]; false when it didn't confirm. Its token goes to no address but its own, and to no other Home Assistant there. */
    private fun end(auth: StoredAuth, reason: String): Boolean {
        if (!canRevoke(auth, reason)) return false
        return revoke(auth, reason)
    }

    /** True only when Home Assistant answers `400 invalid_grant` for [auth] at its own Home Assistant. */
    private fun proveGone(auth: StoredAuth, reason: String): Boolean {
        if (!canRevoke(auth, reason)) return false
        return (tokens.refresh(auth) as? TokenResult.Error)?.isRevoked == true
    }

    /** Nothing more is tried for [auth], unless its home in Pocket has to let go of it yet. Returns true if removed from storage. */
    private fun settleLocked(auth: StoredAuth): Boolean {
        inHand -= auth.refreshToken
        movedLogged -= auth.refreshToken
        keepProvedAt -= auth.refreshToken
        return if (auth.refreshToken in lentLeft) {
            finishAt = clock() + FINISH_AGAIN_MS
            false
        } else {
            prefs.forgetEnding { it == auth }
        }
    }

    /** When [finishSignOuts] looks next, and how often it has tried. */
    @Volatile private var finishAt = 0L
    private var finishTries = 0
    @Volatile private var unfinished = false

    /** The app ended while somebody signed out, and Home Assistant hasn't confirmed it since. Until somebody signs in. */
    val signOutUnfinished: Boolean get() = unfinished && signIns == 0

    /**
     * Every few seconds on a wall panel: goes on with the sign-outs the app ended in the middle of. Nobody is signed in with them any
     * more. Home Assistant may come up after the panel, as after a power cut: it's asked again for some minutes.
     */
    fun finishSignOuts() {
        if (!::prefs.isInitialized || clock() < finishAt || home() != null) return
        val now = clock()
        var waitUntil = Long.MAX_VALUE
        val left = synchronized(homeLock) {
            val all = prefs.endingSignIns() ?: return // the key store is out
            if (all.isEmpty()) { finishAt = Long.MAX_VALUE; return }
            all.filter { entry ->
                val token = entry.auth.refreshToken
                if (token in inHand) return@filter false
                val provedAt = if (entry.keepAsking) keepProvedAt[token] else null
                if (provedAt != null) {
                    val due = provedAt + KEEP_CONFIRM_MS
                    if (now < due) {
                        if (due < waitUntil) waitUntil = due
                        return@filter false
                    }
                }
                true
            }.onEach { inHand += it.auth.refreshToken }
        }
        if (left.isEmpty()) {
            if (waitUntil != Long.MAX_VALUE) finishAt = waitUntil
            return
        }
        val anyInitial = left.any { e -> !e.keepAsking || synchronized(homeLock) { e.auth.refreshToken !in keepProvedAt } }
        val tries = if (anyInitial && finishTries < FINISH_TRIES) ++finishTries else finishTries
        val last = tries >= FINISH_TRIES
        val nextRegular = now + if (last && left.any { it.keepAsking }) FINISH_SLOW_MS else FINISH_AGAIN_MS
        finishAt = minOf(nextRegular, waitUntil)
        unfinished = true
        apart {
            synchronized(homeLock) { left.forEach { endLentLocked(it.auth) } } // first: that one waits for nobody
            val confirmed = HashSet<StoredAuth>()
            var earliestSecondProof = Long.MAX_VALUE
            for (entry in left) {
                val auth = entry.auth
                val token = auth.refreshToken
                if (!entry.keepAsking) {
                    if (runCatching { end(auth, "app-restarted") }.getOrDefault(false)) confirmed += auth
                } else {
                    val hadFirst = synchronized(homeLock) { token in keepProvedAt }
                    if (!hadFirst) {
                        // First check: revoke + prove 400 invalid_grant, then wait >= 5 s in memory before settling.
                        val firstOk = runCatching { end(auth, "app-restarted") && proveGone(auth, "app-restarted") }.getOrDefault(false)
                        if (firstOk) {
                            val t = clock()
                            synchronized(homeLock) { keepProvedAt[token] = t }
                            val due = t + KEEP_CONFIRM_MS
                            if (due < earliestSecondProof) earliestSecondProof = due
                        } else {
                            synchronized(homeLock) { keepProvedAt -= token }
                        }
                    } else {
                        // Second check (>= 5 s later): must still be 400 invalid_grant; any outage or revival starts over.
                        if (runCatching { proveGone(auth, "app-restarted") }.getOrDefault(false)) {
                            confirmed += auth
                        } else {
                            synchronized(homeLock) { keepProvedAt -= token }
                        }
                    }
                }
            }
            val settledKeep = ArrayList<StoredAuth>()
            synchronized(homeLock) {
                for (entry in left) {
                    val auth = entry.auth
                    if (auth in confirmed || (last && !entry.keepAsking)) {
                        val removed = settleLocked(auth)
                        if (removed && entry.keepAsking && auth in confirmed) settledKeep += auth
                    } else {
                        inHand -= auth.refreshToken
                    }
                }
                if (earliestSecondProof < finishAt) finishAt = earliestSecondProof
                if (confirmed.size == left.size) unfinished = false
            }
            val ctx = app
            if (ctx != null) {
                for (auth in settledKeep) {
                    runCatching { PanelAccountCoordinator.onAdminRevokeConfirmed(ctx, auth) }
                }
            }
        }
    }

    /** The panel has another Home Assistant, or starts over: what the one before was to be told stays untold. */
    fun forgetSignOuts() {
        if (::prefs.isInitialized) synchronized(homeLock) {
            prefs.forgetEnding { true }
            inHand.removeAll(panelClaimed)
            panelClaimed.clear()
            keepProvedAt.clear()
            movedLogged.clear()
            unfinished = false
        }
    }

    /** Ending sign-ins currently held by the wall-panel account screen until Continue or another sign-in. Under [homeLock]. */
    private val panelClaimed = HashSet<String>()

    /**
     * Atomically swaps a wall panel's active sign-in from [oldAdmin] (matching [expectedEpoch]) to
     * [newAuth] with [first] cached, recording [oldAdmin] as an ordinary `EndingSignIn` in the same
     * write and claiming it in [inHand] until [finishPanelEnding] or [wakeFinishSignOuts] releases it.
     */
    internal fun swapPanelAccount(
        expectedEpoch: Long,
        oldAdmin: StoredAuth,
        newAuth: StoredAuth,
        first: TokenResult.Ok,
    ): PanelAccountAuthBridge.SwapResult {
        if (!::prefs.isInitialized || prefs.pocket || home() != null) return PanelAccountAuthBridge.SwapResult.SignInChanged
        var change: AuthChange? = null
        val result = synchronized(homeLock) {
            if (prefs.signInEnded || prefs.placeEnded || !FrontendUrls.sameOrigin(oldAdmin.haBase, prefs.haBase)) {
                return@synchronized PanelAccountAuthBridge.SwapResult.Moved
            }
            if (cache.generation() != expectedEpoch) return@synchronized PanelAccountAuthBridge.SwapResult.SignInChanged
            val read = runCatching { prefs.authState() }.getOrElse { AuthRead.Unavailable }
            if (read is AuthRead.Unavailable) return@synchronized PanelAccountAuthBridge.SwapResult.StoreFailed
            val cur = (read as? AuthRead.Present)?.auth
            if (cur == null || cur.refreshToken != oldAdmin.refreshToken) {
                return@synchronized PanelAccountAuthBridge.SwapResult.SignInChanged
            }
            val c = try {
                changeAuthLocked(next = newAuth, first = first, expectedEpoch = expectedEpoch, ending = true)
            } catch (e: SignInNotStored) {
                AuthLog.w("panel account swap could not be stored: ${e.message}")
                return@synchronized PanelAccountAuthBridge.SwapResult.StoreFailed
            }
            if (!c.changed) return@synchronized PanelAccountAuthBridge.SwapResult.SignInChanged
            inHand += oldAdmin.refreshToken
            panelClaimed += oldAdmin.refreshToken
            signedInAnew()
            change = c
            PanelAccountAuthBridge.SwapResult.Swapped
        }
        change?.let {
            afterAuthChange(it)
            ensureDashboards()
        }
        return result
    }

    /**
     * Reads the sealed ending sign-in matching [adminMark] under [homeLock] in three states so
     * Keystore outages are never mistaken for absence. When [claim] is true, claims it in [inHand].
     */
    internal fun readPanelEnding(adminMark: String, claim: Boolean = false): EndingRead {
        if (!::prefs.isInitialized || prefs.pocket || home() != null) return EndingRead.Absent
        return synchronized(homeLock) {
            val all = prefs.endingSignIns() ?: return@synchronized EndingRead.Unavailable
            val entry = all.lastOrNull { PanelAccountRecovery.tokenMark(it.auth.refreshToken) == adminMark }
                ?: return@synchronized EndingRead.Absent
            if (entry.haId != null && entry.haId != prefs.haUrlId) {
                prefs.forgetEnding { it == entry.auth }
                inHand -= entry.auth.refreshToken
                panelClaimed -= entry.auth.refreshToken
                return@synchronized EndingRead.Absent
            }
            if (claim) {
                inHand += entry.auth.refreshToken
                panelClaimed += entry.auth.refreshToken
            }
            EndingRead.Present(entry.auth)
        }
    }

    /**
     * Completes or pauses the active panel-account revoke attempt under [homeLock]. When [confirmed]
     * is true, removes [auth] from `ending_signins` (false if Keystore couldn't save). When
     * [confirmed] is false and [keepClaimed] is true, keeps [auth] claimed while the screen stays up;
     * otherwise releases it to [finishSignOuts] with a fresh retry count.
     */
    internal fun finishPanelEnding(auth: StoredAuth, confirmed: Boolean, keepClaimed: Boolean = false): Boolean {
        if (!::prefs.isInitialized || prefs.pocket || home() != null) return false
        return synchronized(homeLock) {
            if (confirmed) {
                val removed = prefs.forgetEnding { it == auth }
                if (removed) {
                    inHand -= auth.refreshToken
                    panelClaimed -= auth.refreshToken
                    keepProvedAt -= auth.refreshToken
                    movedLogged -= auth.refreshToken
                }
                removed
            } else if (keepClaimed) {
                inHand += auth.refreshToken
                panelClaimed += auth.refreshToken
                true
            } else {
                inHand -= auth.refreshToken
                panelClaimed -= auth.refreshToken
                finishTries = 0
                finishAt = 0L
                true
            }
        }
    }

    /** Releases any panel-claimed ending sign-ins and wakes [finishSignOuts] with a fresh retry count. */
    internal fun wakeFinishSignOuts() {
        if (!::prefs.isInitialized || prefs.pocket || home() != null) return
        synchronized(homeLock) {
            inHand.removeAll(panelClaimed)
            panelClaimed.clear()
            if (prefs.endingSignIns()?.isNotEmpty() == true) {
                finishTries = 0
                finishAt = 0L
            }
        }
    }

    /** What was there when someone signed out of a home. Another thread may change any of it before their sign-out gets its turn. */
    private class SignOutAsk(val epoch: Long, val token: String?, val context: String?)

    private fun webContext(space: String) = app?.let { WebContexts.current(it, space) }

    /**
     * Pocket: signs out of the home [home], whichever is open by then. The app lets go of the sign-in first and revokes it
     * after: that home may be out of reach, and nobody waits for it to answer.
     */
    private fun signOutOf(home: String, reason: String, done: (signedOut: Boolean) -> Unit) {
        val ask = synchronized(homeLock) {
            val homes = prefs.homes
            SignOutAsk(cache.generation(), homes?.signIn(home)?.refreshToken, homes?.get(home)?.let { webContext(it.space) })
        }
        apart {
            val homes = prefs.homes
            val was = homes?.get(home)
            val (auth, on) = synchronized(homeLock) {
                if (homes == null || was == null) return@synchronized null to null
                val open = homes.current?.id == home
                if (open && cache.generation() != ask.epoch) return@synchronized null to null
                val now = homes.signIn(home)
                if (now?.refreshToken != ask.token) return@synchronized null to null
                toRevoke(homes, was)
            }
            // An expired sign-in still has a page. Use the same release and notification order.
            val answer = if (was == null) false else clearHome(home, auth, ask)
            val cleared = answer == true
            val noSignInLeft = synchronized(homeLock) { homes?.let { it.signIn(home) == null && it.signInsReadable } == true }
            done(cleared || answer != null && noSignInLeft)
            if (cleared && auth != null && was != null) revokeApart(auth, on, was, reason)
        }
    }

    /**
     * Pocket HTTPS refresh refusal: decides removal and the resulting sign-in number under one [homeLock] acquisition,
     * so a replacement or an A → B → A home bounce never deletes the new sign-in or stamps `signedOut` onto it (#4789).
     */
    private fun clearHomeRefused(home: String, ended: StoredAuth, expectedEpoch: Long, code: String, backgroundOnly: Boolean): Access.Failed {
        var openChange: AuthChange? = null
        val answer = synchronized(homeLock) {
            val homes = prefs.homes ?: return@synchronized Access.Failed(code, signedOut = false, signIn = expectedEpoch)
            val here = homes.current?.id == home
            if (here && cache.generation() != expectedEpoch) {
                return@synchronized Access.Failed("sign_in_changed", signedOut = false, signIn = expectedEpoch)
            }
            if (homes.signIn(home)?.refreshToken != ended.refreshToken) {
                return@synchronized if (here) Access.Failed("sign_in_changed", signedOut = false, signIn = expectedEpoch) else ANOTHER_HOME
            }
            if (here && !backgroundOnly) {
                val change = changeAuthLocked(next = null, expectedEpoch = expectedEpoch)
                openChange = change
                if (!change.changed) Access.Failed("sign_in_changed", signedOut = false, signIn = expectedEpoch)
                else Access.Failed(code, signedOut = true, signIn = change.epoch)
            } else {
                if (!takenOut(home, ended.haBase) && !notThere(home, ended, code) && proves(home, ended.haBase)) {
                    try {
                        homes.keepSignIn(home, null)
                        homes.change(home) { it.copy(dashboards = "") }
                    } catch (e: SignInNotStored) {
                        AuthLog.w("${e.message}; it stays until the key store is back")
                    }
                }
                ANOTHER_HOME
            }
        }
        openChange?.let { afterAuthChange(it) }
        return answer
    }

    /**
     * Deletes [ended], the sign-in of the home [home], unless it has another one by now. The open home's goes through
     * [changeAuthLocked]; another home's alone, and no screen hears of it. Null when that couldn't be saved.
     * [ask]: someone signed out. When the sign-in ran out before their turn, the page's settings are all that's left to go.
     */
    private fun clearHome(home: String, ended: StoredAuth?, ask: SignOutAsk? = null): Boolean? {
        var openChange: AuthChange? = null
        val cleared = synchronized(homeLock) {
            val homes = prefs.homes ?: return false
            val here = homes.get(home)
            if (ended == null && (!homes.signInsReadable || here == null)) return false
            val now = homes.signIn(home)
            val ranOut = ask?.token != null && now == null && homes.signInsReadable
            // Someone else signed in and out since when the context is another one: nothing of this sign-out's is left.
            val ours = if (ranOut) here != null && webContext(here.space) == ask?.context else now?.refreshToken == ended?.refreshToken
            if (!ours) return ended != null && homes.signInsReadable
            if (homes.current?.id == home) {
                val expectedEpoch = ask?.epoch?.takeUnless { ranOut }
                if (expectedEpoch != null && cache.generation() != expectedEpoch) return false
                val leftBefore = leftHome
                if (ask != null && ended != null && !ranOut) leftHome = home // before the sign-in goes: Pocket reads both without the lock
                val change = changeAuthLocked(next = null, expectedEpoch = expectedEpoch, deliberate = ask != null)
                if (!change.cleared) leftHome = leftBefore
                openChange = change
                return@synchronized change.cleared.takeUnless { change.notSaved }
            }
            try {
                homes.keepSignIn(home, null, retire = ask != null)
                homes.change(home) { it.copy(dashboards = "") }
                true
            } catch (e: SignInNotStored) {
                AuthLog.w("${e.message}; it stays until the key store is back")
                null
            }
        }
        openChange?.let { afterAuthChange(it) }
        return cleared
    }

    /** The home someone signed out of, until [takeLeftHome]: they're done there, unlike one whose Home Assistant ended the sign-in. */
    @Volatile private var leftHome: String? = null

    /** Whether someone just signed out of the open home themselves. Once. */
    fun takeLeftHome(): Boolean = (leftHome != null && leftHome == home()).also { leftHome = null }
}
