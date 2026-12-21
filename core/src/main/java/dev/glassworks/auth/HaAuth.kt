package dev.glassworks.auth

import dev.glassworks.SignInNotStored
import android.content.Context
import android.os.Handler
import android.os.Looper
import dev.glassworks.i18n.Catalog
import dev.glassworks.manage.ManagePage
import dev.glassworks.KioskPrefs
import dev.glassworks.manage.orWithout
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import dev.glassworks.glassworks
import dev.glassworks.frame.nodeName
import dev.glassworks.manage.PanelHosts
import dev.glassworks.dashboard.Dashboard
import dev.glassworks.dashboard.DashboardCompatibility
import dev.glassworks.dashboard.DashboardPlanner
import dev.glassworks.dashboard.DashboardSession
import dev.glassworks.dashboard.DashboardOptions
import dev.glassworks.dashboard.Dashboards
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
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
        data class Ok(val accessToken: String, val expiresIn: Long, val signIn: Long = 0L) : Access() {
            override fun toString() = "Ok(expiresIn=$expiresIn, signIn=$signIn)"
        }
        data class Failed(val reason: String, val signedOut: Boolean) : Access()
    }

    /** The Manage log reads it as "Setup" (S1Manage.logSource). */
    /** Tight timeout for the sign-in dashboard lookup so it finishes fast on the LAN and never stalls sign-in. */
    private const val DASHBOARDS_TIMEOUT_MS = 2_000
    private const val SIGNIN_DASHBOARDS_WAIT_MS = 2_000L

    private lateinit var prefs: KioskPrefs
    private val main = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "ha-auth").apply { isDaemon = true } }
    private val http = UrlConnectionPoster()
    private val cache = AccessTokenCache()
    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
    private val dashboardsFetchedFor = AtomicReference<StoredAuth?>(null)
    private val dashboardGateway = HaGatewayClient { url ->
        WsHaSocket.connect(url, connectTimeoutMs = DASHBOARDS_TIMEOUT_MS, readTimeoutMs = DASHBOARDS_TIMEOUT_MS)
    }
    /** Fetches the user's Lovelace dashboards over HA's websocket; replaceable in tests. */
    @Volatile var dashboardClient: (base: String, token: String) -> List<Dashboard>? = dashboardGateway::dashboards
    private var server: HttpServer? = null
    /**
     * The sign-in server's pending sign-ins ([signInStates]), made once per process and kept across server restarts, so
     * a factory reset drops the ones the live server holds ([forgetPendingSignIns]).
     */
    /** The Manage page while the server runs: the settings menu's Overview shows and does what its Overview does. */
    var manage: ManagePage? = null
        private set

    @Volatile private var app: Context? = null

    /** The refresh token this process last saw stored, or null when none or not read yet: whether a new one replaced it. */
    @Volatile private var knownRefreshToken: String? = null

    /** The panel now holds [now]'s sign-in: the warm start of another one goes ([HaPageData.signInReplaced]). */
    private fun signInNow(now: StoredAuth?) {
        DashboardCompatibility.clear()
        val before = knownRefreshToken
        knownRefreshToken = now?.refreshToken
        app?.cacheDir?.let { dev.glassworks.web.HaPageData.signInReplaced(it, before, now?.refreshToken) }
    }

    @Synchronized
    fun init(context: Context) {
        if (!::prefs.isInitialized || app !== context.applicationContext) prefs = KioskPrefs(context.applicationContext)
        app = context.applicationContext
    }

    /**
     * Signed in to the dashboard's Home Assistant: what every screen means by "signed in" (the setup screen, the
     * phone's setup page, Manage, the settings menu, HA's *Signed in* sensor). False after Home Assistant moved
     * ([movedAway]), although the old sign-in is still stored (#467).
     */
    val signedIn: Boolean get() = stored != null
    internal val signInGeneration: Long get() = cache.generation()

    /** The HA base URL the stored token belongs to, if a sign-in is stored (also after a move). */
    val signedInBase: String? get() = if (::prefs.isInitialized) prefs.auth?.haBase else null

    /** The stored sign-in, if it is for the dashboard's Home Assistant (see [signedIn]); its token is redacted from toString. */
    val stored: StoredAuth? get() = if (::prefs.isInitialized) prefs.auth?.takeIf { it.isFor(prefs.haBase) } else null

    /**
     * Signed in, but the dashboard's Home Assistant is at another address than the sign-in's ([StoredAuth.isFor]):
     * no token goes anywhere, and the setup screen asks for the sign-in again (#467).
     */
    val movedAway: Boolean get() = ::prefs.isInitialized && prefs.auth?.isFor(prefs.haBase) == false

    /** Listener gets the new signed-in state on the main thread. */
    fun addListener(l: (Boolean) -> Unit) { listeners += l }
    fun removeListener(l: (Boolean) -> Unit) { listeners -= l }

    /**
     * Asks [base]'s Home Assistant who the panel's stored sign-in is (`auth/current_user`) and answers
     * with the name, or null, on a thread of its own: the page's token refreshes don't wait for it.
     */
    fun askAccount(base: String, done: (String?) -> Unit) {
        accessToken(force = false) { a ->
            val token = (a as? Access.Ok)?.accessToken ?: return@accessToken done(null)
            Thread({
                done(HaGatewayClient { url -> WsHaSocket.connect(url) }.currentUser(base, token)?.name)
            }, "ha-account").apply { isDaemon = true }.start()
        }
    }

    /**
     * Asks the dashboard's Home Assistant for the signed-in user's profile language
     * ([HaGatewayClient.profileLanguage]) and answers on a thread of its own: null when it couldn't ask or HA didn't
     * answer. Only to the Home Assistant of the sign-in stored when it starts ([ProfileLanguageAsk]). For
     * dev.glassworks.i18n.PanelLanguage.
     */
    fun askProfileLanguage(done: (HaGatewayClient.ProfileLanguage?) -> Unit) = ProfileLanguageAsk.ask(
        stored = { stored },
        token = { got -> accessToken(force = false) { a -> got((a as? Access.Ok)?.accessToken) } },
        background = { work -> Thread(work, "ha-language").apply { isDaemon = true }.start() },
        read = { base, token -> HaGatewayClient { url -> WsHaSocket.connect(url) }.profileLanguage(base, token) },
        done = done,
    )

    private fun notifyChanged() {
        val v = signedIn
        main.post { listeners.forEach { runCatching { it(v) } } }
    }

    /**
     * Starts the panel's web server on [OAuth.SIGNIN_PORT] (retries if the port is busy): the QR-code
     * sign-in pages ([SignInServer]) and, behind them, the app's Manage page ([dev.glassworks.Glassworks.managePage], #33).
     */
    @Synchronized
    fun startServer(context: Context) {
        init(context)
        if (server != null) return
        // A Manage page that can't load (a class Android 6 refuses, #435) leaves the QR pages up, and the app with them.
        val m = manage ?: orWithout("The Manage page", { AuthLog.w(it) }) {
            val page = context.glassworks.managePage(context, prefs)
            try {
                page.startLog()
            } catch (e: Throwable) {
                // What did start stops, and a later start builds the page again rather than reuse this one.
                runCatching { page.stopLog() }
                throw e
            }
            page
        }?.also { manage = it }
        val s = m?.http(OAuth.SIGNIN_PORT) ?: return
        // Setup over the LAN (#34) shares the port: the setup channel's own loop, gated by pairing with the panel's code.
        try {
            s.start()
            server = s
        } catch (e: IOException) {
            AuthLog.w("Cannot listen on ${OAuth.SIGNIN_PORT}: ${e.message}; retrying in 10 s")
            // Cancelled by stopServer: a stopped service mustn't get its web server back (CodeRabbit on #534).
            val retry = Runnable { bindRetry = null; startServer(context) }
            bindRetry = retry
            main.postDelayed(retry, 10_000)
        }
    }

    /** The pending retry when the port was busy, until it runs or [stopServer] cancels it. */
    private var bindRetry: Runnable? = null

    @Synchronized
    fun stopServer() {
        bindRetry?.let(main::removeCallbacks)
        bindRetry = null
        server?.stop()
        server = null
        manage?.stop()
        manage = null
    }

    /**
     * Best-effort background fetch of Lovelace dashboards when the panel is signed in and no list has been
     * reported in this process yet (e.g. before the dashboard frontend finishes booting). Runs at most once per sign-in.
     */
    fun ensureDashboards() {
        val auth = stored ?: return
        if (Dashboards.latest != null) return
        val prev = dashboardsFetchedFor.get()
        if (prev == auth || !dashboardsFetchedFor.compareAndSet(prev, auth)) return
        accessToken(force = false) { a ->
            val token = (a as? Access.Ok)?.accessToken ?: return@accessToken
            fetchDashboards(auth, token, waitMs = 0L)
        }
    }

    internal fun dashboardSession(): DashboardSession? {
        val epoch = signInGeneration
        if (!::prefs.isInitialized) return null
        val base = prefs.haBase ?: return null
        val auth = prefs.auth ?: return null
        if (!auth.isFor(base) || epoch != signInGeneration) return null
        return DashboardSession(auth, epoch)
    }

    internal fun checkDashboards(
        session: DashboardSession, paths: List<String>, planner: DashboardPlanner,
        current: () -> Boolean, publish: (String, Int) -> Unit,
    ) {
        val context = app ?: return
        accessToken(force = false) { access ->
            if (access !is Access.Ok || access.signIn != session.epoch || !current()) return@accessToken
            Thread({
                val origin = OAuth.origin(session.auth.haBase) ?: return@Thread
                dashboardGateway.checkDashboards(origin, access.accessToken, paths, current, publish) { user, resources, config ->
                    planner.openingView(context, origin, user, resources, config)
                }
            }, "ha-dashboard-checks").apply { isDaemon = true }.start()
        }
    }

    /** Fetches [auth]'s dashboards on a daemon thread, waiting up to [waitMs] so immediate setup reads see them. */
    private fun fetchDashboards(auth: StoredAuth, token: String, waitMs: Long) {
        val t = Thread({
            val list = try {
                dashboardClient(auth.haBase, token)
            } catch (e: Throwable) {
                AuthLog.w("fetching Lovelace dashboards failed: ${e.message ?: e.javaClass.simpleName}")
                null
            } ?: return@Thread
            if (!::prefs.isInitialized || prefs.auth != auth) return@Thread
            prefs.dashboardsJson = DashboardOptions.toJson(list)
            Dashboards.report(list)
            AuthLog.i("Fetched ${list.size} Lovelace dashboard(s) from ${auth.haBase}")
        }, "ha-dashboards").apply { isDaemon = true; start() }
        if (waitMs > 0L) runCatching { t.join(waitMs) }
    }

    /**
     * Gets an access token (cached until 60 s before `expires_in`, or refreshed with
     * `grant_type=refresh_token`); [force] skips the cache. [done] runs on the auth thread.
     * An `invalid_grant` / `access_denied` reply (token revoked in HA) deletes the refresh token.
     */
    fun accessToken(force: Boolean, done: (Access) -> Unit) {
        exec.execute {
            // Read before the sign-in and the cache: a token is never labelled with a later sign-in than its own, and a
            // refresh caches its answer only while this is still the sign-in (putIf).
            val epoch = cache.generation()
            val auth = prefs.auth
            if (auth != null && knownRefreshToken == null) knownRefreshToken = auth.refreshToken
            if (auth == null) { done(Access.Failed("not signed in", signedOut = true)); return@execute }
            // Before the cache: a cached token must not go out either.
            if (!auth.isFor(prefs.haBase)) { done(Access.Failed("Home Assistant moved", signedOut = false)); return@execute }
            if (auth.longLived) { done(Access.Ok(auth.refreshToken, 3600L, epoch)); return@execute }
        done(Access.Failed("not a long-lived token", signedOut = true))
        }
    }

    /** The outcome of [signInWithToken]. */
    sealed interface LongLived {
        object Stored : LongLived
        object NoHa : LongLived
        object Refused : LongLived
        class NotStored(val message: String?) : LongLived
    }

    /**
     * Signs in with a long-lived access token made in Home Assistant and typed into Manage or Settings. Home Assistant
     * is asked about the token first; then it is kept as the panel's sign-in. Nothing is refreshed, so it works until
     * it is deleted in Home Assistant.
     */
    fun signInWithToken(raw: String, done: (LongLived) -> Unit) {
        val base = if (::prefs.isInitialized) prefs.haBase else null
        val token = raw.trim()
        if (base == null) return done(LongLived.NoHa)
        if (token.isEmpty() || token.length > 4096 || token.any { it.code <= 0x20 || it.code >= 0x7f }) return done(LongLived.Refused)
        exec.execute {
            val user = runCatching { HaGatewayClient { url -> WsHaSocket.connect(url) }.currentUser(base, token) }.getOrNull()
            if (user == null) { done(LongLived.Refused); return@execute }
            val auth = StoredAuth(base, StoredAuth.CLIENT_LONG_LIVED, token)
            val replaced = prefs.auth
            try { prefs.auth = auth } catch (e: SignInNotStored) { done(LongLived.NotStored(e.message)); return@execute }
            if (knownRefreshToken == null) knownRefreshToken = replaced?.refreshToken
            signInNow(auth)
            cache.clear()
            dashboardsFetchedFor.set(null)
            AuthLog.i("Long-lived token stored for $base")
            notifyChanged()
            ensureDashboards()
            done(LongLived.Stored)
        }
    }
    /**
     * Revokes the refresh token at HA (best effort) and deletes it. [done] on the auth thread, with false
     * when the token couldn't be deleted (the key store is down: it stays, and signs in again once it's back).
     */
    fun signOut(reason: String, done: (signedOut: Boolean) -> Unit = {}) {
        exec.execute {
            val auth = prefs.auth
            when {
                auth == null -> Unit
                auth.longLived -> AuthLog.i("Signed out ($reason); the long-lived token stays in Home Assistant until it is deleted there")
                // Revoking sends the token: never to an address that isn't the sign-in's own.
                !auth.isFor(prefs.haBase) -> AuthLog.i("Signed out ($reason); Home Assistant moved, so no revoke sent")
                else -> AuthLog.i("Signed out ($reason)")
            }
            done(clearLocal())
        }
    }

    /** Deletes the stored sign-in; false when it couldn't be (the key store is down, so the sealed token stays). */
    private fun clearLocal(): Boolean {
        val had = prefs.hasAuth
        val cleared = try { prefs.auth = null; true } catch (e: SignInNotStored) { AuthLog.w("${e.message}; it stays until the key store is back"); false }
        cache.clear()
        dashboardsFetchedFor.set(null)
        Dashboards.clear()
        DashboardCompatibility.clear()
        // What Vitro kept of this sign-in's dashboards and themes for a faster start goes with it.
        knownRefreshToken = null
        app?.cacheDir?.let(dev.glassworks.web.HaPageData::forgetWarmStart)
        if (had) notifyChanged()
        return cleared
    }
}
