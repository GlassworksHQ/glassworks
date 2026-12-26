/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.SignInNotStored
import dev.glassworks.i18n.Catalog
import dev.glassworks.web.LocalName
import dev.glassworks.web.LocalRoute
import dev.glassworks.web.PageShell
import dev.glassworks.web.PageShell.Look
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

private val T = Catalog("auth")

/** Log facade: android.util.Log on the device, stdout in JVM tests. Never pass secrets. */
object AuthLog {
    private const val TAG = "Glassworks.Auth"
    private val onAndroid = System.getProperty("java.vendor")?.contains("Android") == true
    fun i(msg: String) = if (onAndroid) { android.util.Log.i(TAG, msg); Unit } else println("I/$TAG: $msg")
    fun w(msg: String, t: Throwable? = null) =
        if (onAndroid) { android.util.Log.w(TAG, msg, t); Unit } else println("W/$TAG: $msg ${t ?: ""}")
}

/**
 * The panel's sign-in web server (plain HTTP on the LAN, default port 8099). The phone scans the QR
 * code for `http://<panel-ip>:8099/signin` and:
 *
 * 1. `GET /signin` → `302` to `<HA>/auth/authorize?response_type=code&client_id=http://<host>/&
 *    redirect_uri=http://<host>/callback&state=<random>&code_challenge=<S256>&
 *    code_challenge_method=S256`, `<host>` being the `Host` header the phone
 *    used (so client_id and redirect_uri always share scheme + netloc, which is what HA's IndieAuth
 *    `verify_redirect_uri` accepts without fetching anything).
 * 2. The user signs in to HA on the phone; HA's frontend sends the phone to
 *    `/callback?code=…&state=…`.
 * 3. `GET /callback` → the state is checked (single use, 10 min), the code is exchanged at
 *    `<HA>/auth/token` with the same client_id and the PKCE `code_verifier`, and [onSignedIn] gets
 *    the refresh token. The phone sees "Panel signed in ✓".
 *
 * The setup page (`/setup`, #453) starts the same flow in its own tab with `[CONTINUE]?then=setup`. That
 * sign-in is bound to the browser with a cookie holding its state ([HANDOFF] and a slot), and its callback sends
 * the browser back to the setup page ([SETUP_RETURN]) instead of showing the done page. A callback for it
 * without that cookie is refused before the code is used. A QR sign-in can finish in another browser, but only
 * the original browser can receive an invitation to add this panel ([PanelApproval]).
 *
 * Once the panel is signed in ([signedIn]), `/signin`, [CONTINUE] and `/callback` no longer replace that sign-in for
 * anyone on the network: only a browser signed in to the Manage page ([Request.manage]) may. (The panel's screen shows
 * its sign-in QR code only while it isn't signed in.) Otherwise a phone on the LAN, or a page that sends a browser to
 * `/signin/continue` (login CSRF), could swap the panel's Home Assistant account for its own. A sign-in started before
 * the panel signed in another way doesn't replace it either. After a sign-out, a revoked token or a move of Home
 * Assistant ([HaAuth.movedAway]) the panel isn't signed in, and these pages work for anyone again.
 *
 * `/thread` and `/thread/callback` are the same flow for [ThreadJoin]: an administrator signs in once
 * so the panel can read HA's Thread dataset; the tokens are revoked right after. `/thread` only works
 * while the panel shows its QR code ([ThreadJoin.armed]).
 *
 * Pure JVM (tested in SignInServerTest against a fake HA).
 */
class SignInServer(
    private val port: Int,
    /** HA base URL (`http://host:8123`), or null if not known yet. */
    private val haBase: () -> String?,
    private val tokens: HaTokenClient,
    /** Called with the new credentials (on the connection thread). */
    private val onSignedIn: (StoredAuth, TokenResult.Ok) -> Unit,
    private val states: StateStore = StateStore(),
    /** "Join Home Assistant's Thread network" (`/thread`), or null to not serve it. */
    private val thread: ThreadJoin? = null,
    /**
     * The address to listen on, or null for every address (the panel: phones reach it on the LAN).
     * Tests pass the loopback address they connect to. On macOS a wildcard listener can get a port
     * another process holds on 127.0.0.1, and that process then answers 127.0.0.1 (#99).
     */
    private val bindAddress: InetAddress? = null,
    /**
     * How the panel reaches a pending sign-in's Home Assistant when it trades the code ([exchangeBase]): as started,
     * or through the address discovery found in place of a `.local` name this Android can't resolve
     * ([LocalName.route], the dashboard's own routing). The panel's [haBase] is read at `/signin`, and the address may
     * come only after it: Kiln's sign-in opens right after Home Assistant's `.local` name is set, before discovery.
     */
    private val reach: (String) -> LocalRoute = { LocalRoute.AsSet(it) },
    /** How long a code exchange waits for discovery to find a `.local` Home Assistant's address ([LocalRoute.NoAddressYet]). */
    private val addressWaitMs: Long = 5_000,
    /** The panel is signed in to the dashboard's Home Assistant ([HaAuth.signedIn]): a new sign-in would replace it. */
    private val signedIn: () -> Boolean = { false },
    /** What the phone that scanned the panel's code is doing, for the panel's own screen. On a connection thread. */
    private val onPhone: (Phone) -> Unit = {},
    /**
     * What goes with the code that is on the panel's screen now (`/signin?<this>`), or null without one. Only a visit with it,
     * and a sign-in that began there, reaches [onPhone]. It decides what the screen says and nothing else: it is no
     * protection, and `/signin` without it signs in just the same.
     */
    private val onScreen: () -> String? = { null },
) {
    /** A sign-in from the panel's QR code, as the panel hears of it. That it worked is [onSignedIn]'s to say. */
    enum class Phone {
        /** A phone opened the page the code leads to. */
        OPENED,

        /** It came back after its ten minutes. */
        RAN_OUT,

        /** Home Assistant, or whoever holds the phone, said no; or the panel couldn't finish it. */
        FAILED,
    }


    internal var approval: PanelApproval? = null
    private var serverSocket: ServerSocket? = null
    @Volatile private var running = false
    private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "signin-http").apply { isDaemon = true } }
    private val ids = AtomicInteger()
    /**
     * Saving a sign-in is one step with deciding it may be saved: [callback] checks before it trades the code and the
     * trade takes a while, so two callbacks can both pass while the panel isn't signed in (first setup, two phones).
     * [stores] counts the sign-ins saved here; a callback that sees it moved during its trade saved over nothing yet,
     * and doesn't.
     */
    private val saveLock = Any()
    private var stores = 0

    val localPort: Int get() = serverSocket?.localPort ?: -1

    @Throws(IOException::class)
    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(bindAddress, port))
        serverSocket = ss
        running = true
        Thread({
            while (running) {
                val s = try { ss.accept() } catch (e: IOException) { if (running) AuthLog.w("accept failed", e); break }
                pool.execute { serve(s) }
            }
        }, "signin-accept").apply { isDaemon = true; start() }
        AuthLog.i("Sign-in server listening on ${ss.localPort}")
    }

    fun stop() {
        approval?.stop()
        running = false
        try { serverSocket?.close() } catch (_: IOException) {}
        serverSocket = null
        pool.shutdownNow()
    }

    class Request(
        val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>,
        /** The browser holds a Manage session (ManageServer's own cookie, checked there): it may replace the sign-in. */
        val manage: Boolean = false,
        val body: ByteArray = ByteArray(0),
    )

    class Response(
        val status: Int, val reason: String, val headers: Map<String, String>, val body: ByteArray,
        /** It says that the sign-in took longer than it may ([expired]). For the panel, not for the phone. */
        val ranOut: Boolean = false,
    )

    private fun serve(s: Socket) {
        val id = ids.incrementAndGet()
        s.use { sock ->
            try {
                sock.soTimeout = 15_000
                val req = readRequest(BufferedInputStream(sock.getInputStream())) ?: return
                val res = handle(req)
                AuthLog.i("[$id] ${req.method} ${req.path} -> ${res.status}")
                write(sock.getOutputStream(), res)
            } catch (e: IOException) {
                AuthLog.w("[$id] ${e.message}")
            }
        }
    }

    /** Routes one request. Public for tests. */
    fun handle(req: Request): Response {
        if (req.path == PanelApproval.PATH) return approval?.handle(req) ?: PanelPage.closed()
        if (req.method != "GET" && req.method != "HEAD") return page(405, "Method Not Allowed", T("auth.page.not_allowed.title"), T("auth.page.not_allowed.body"))
        return when (req.path) {
            "/", "", "/signin" -> if (mayReplace(req)) {
                val shown = onScreen()?.takeIf { req.path == "/signin" && it in req.query }
                landing(shown).also { r -> if (r.status == 200 && shown != null && req.method == "GET" && !signedIn()) onPhone(Phone.OPENED) }
            } else alreadySignedIn()
            // Whether this sign-in may replace a stored one is decided here, once: a sign-in saved by another
            // connection between this check and the pending state doesn't lend it that right.
            CONTINUE -> if (mayReplace(req)) signin(req, replaces = req.manage) else alreadySignedIn()
            "/callback" -> callback(req)
            ThreadJoin.PATH -> threadLanding()
            THREAD_CONTINUE -> threadStart(req)
            ThreadJoin.CALLBACK -> threadCallback(req)
            "/favicon.ico" -> Response(404, "Not Found", mapOf("Content-Type" to "text/plain"), ByteArray(0))
            else -> page(404, "Not Found", T("auth.page.not_found.title"), T("auth.page.not_found.body"))
        }
    }

    /** Not signed in, or someone allowed to replace the panel's sign-in: a browser signed in to Manage. */
    private fun mayReplace(req: Request): Boolean = !signedIn() || req.manage

    /** The panel isn't signed in, or this sign-in was started from Manage, which may replace it. */
    private fun mayStore(pending: PendingSignIn): Boolean = !signedIn() || pending.replaces

    private fun alreadySignedIn() = page(
        409, "Conflict", T("auth.page.already.title"), T("auth.page.already.body"),
        footHtml = MANAGE_FOOT,
    )

    /** What the QR code opens (#63): what signing in is for, and the one way on. */
    private fun landing(shown: String?): Response {
        val ha = haBase()?.let(OAuth::trimBase) ?: return notFoundHa()
        return page(
            200, "OK", T("auth.page.landing.title"), T("auth.page.landing.body"), Look.START,
            tile = haTile(ha), button = button(T("auth.page.continue"), if (shown == null) CONTINUE else "$CONTINUE?$SHOWN=$shown"),
            foot = T("auth.page.landing.foot"),
        )
    }

    private fun notFoundHa() = page(
        503, "Service Unavailable", T("auth.page.no_ha.title"), T("auth.page.no_ha.body", "example" to "<b>homeassistant.local</b>"),
    )

    private fun signin(req: Request, replaces: Boolean): Response {
        val ha = haBase()?.let(OAuth::trimBase) ?: return notFoundHa()
        val host = OAuth.sanitizeHost(req.headers["host"])
            ?: return page(400, "Bad Request", T("auth.page.cant_sign_in"), T("auth.page.wrong_address"))
        val clientId = OAuth.clientId(host)
        val redirect = OAuth.redirectUri(host)
        val then = Then.of(req.query["then"])
        val sign = states.create(clientId, redirect, ha, then = then, replaces = replaces, shown = req.query[SHOWN]?.takeIf { it == onScreen() })
        val location = OAuth.authorizeUrl(ha, clientId, redirect, sign.state, sign.codeChallenge)
        // Lax: HA's redirect back is a top-level GET from another site, and it must carry this cookie. Its slot is
        // one no other pending sign-in holds, so starting another (or a cross-site GET starting one) never replaces
        // it, and there are at most a few. It outlives the state (10 minutes), so a sign-in that ran out still shows
        // the way back to setup.
        if (then == Then.SETUP) check(sign.slot >= 0) { "a setup sign-in without a slot can't be bound" }
        val cookie = when {
            then == Then.SETUP -> "$HANDOFF${sign.slot}=${sign.state}; Path=/callback; HttpOnly; SameSite=Lax; Max-Age=1800"
            then == Then.QR && !replaces && req.method == "GET" && req.query[SHOWN] != null && req.query[SHOWN] == onScreen() ->
                approval?.begin(sign.state, host, ha)
            else -> null
        }
        val bind = cookie?.let { mapOf("Set-Cookie" to it) }.orEmpty()
        return Response(
            302, "Found",
            mapOf("Location" to location, "Cache-Control" to "no-store", "Content-Type" to "text/plain; charset=utf-8") + bind,
            T("auth.page.redirecting").toByteArray(),
        )
    }

    /**
     * A binding cookie is left to run out (30 minutes) rather than deleted: its slot is free again once the state is
     * consumed, so a newer sign-in in the same browser may already hold that name, and a delete would take its binding.
     * A leftover binds nothing: it counts only when its value is the callback's own state, which works once.
     */
    private fun callback(req: Request): Response {
        val state = req.query["state"]?.takeIf { STATE.matches(it) }
        val bound = state != null && bindings(req).any { (_, v) -> MessageDigest.isEqual(v.toByteArray(), state.toByteArray()) }
        val pending = states.consume(state, PendingSignIn.PURPOSE_SIGNIN)
        return callback(req, pending, bound).also { r ->
            // Only what began at the code that's still on the panel, and not what a panel that is signed in turned away.
            if (pending?.shown != null && pending.shown == onScreen() && r.status != 200 && !signedIn()) onPhone(if (r.ranOut) Phone.RAN_OUT else Phone.FAILED)
        }
    }

    private fun callback(req: Request, pending: PendingSignIn?, bound: Boolean): Response {
        val q = req.query
        // Every way out of here says where to start again. A sign-in the panel still knows says where it started; one
        // it doesn't (run out) has only the setup page's cookie to say so, and otherwise the page names every start.
        val then: Then? = pending?.then ?: if (bound) Then.SETUP else null
        val back = if (then == Then.SETUP) backToSetupButton() else ""
        val again = when (then) {
            Then.QR -> T("auth.page.again.qr")
            Then.SETUP -> T("auth.page.again.setup")
            Then.KILN -> T("auth.page.again.kiln")
            null -> T("auth.page.again.unknown")
        }
        q["error"]?.let { err ->
            return page(400, "Bad Request", T("auth.page.canceled"), T("auth.page.ha_answered", "error" to esc(err), "again" to again), button = back)
        }
        pending ?: return expired(then)
        // Signed in since this sign-in started, or started by no one allowed to replace it: the code is not used.
        if (!mayStore(pending)) return alreadySignedIn()
        val seen = synchronized(saveLock) { stores }
        // Another browser finishing the setup page's sign-in (login CSRF): refused, the code is not used. Usually an
        // in-app browser that handed HA's login to the default one: the way back starts it again there.
        if (then == Then.SETUP && !bound) return page(403, "Forbidden", T("auth.page.cant_sign_in"), T("auth.page.other_browser"), button = back)
        val code = q["code"]?.takeIf { it.isNotEmpty() }
            ?: return page(400, "Bad Request", T("auth.page.cant_sign_in"), T("auth.page.no_response", "again" to again), button = back)
        val base = exchangeBase(pending.haBase)
        return when (val r = tokens.exchangeCode(base.url, pending.clientId, code, pending.codeVerifier)) {
            is TokenResult.Ok -> {
                val rt = r.refreshToken
                    ?: return page(502, "Bad Gateway", T("auth.page.cant_sign_in"), T("auth.page.no_session"), button = back)
                val auth = StoredAuth(base.url, pending.clientId, rt)
                var invitation: Response? = null
                val late = synchronized(saveLock) {
                    // Another sign-in was saved while this one traded its code, or the panel was signed in another way
                    // (or the code on its screen went): this one doesn't replace it.
                    if (stores != seen || !mayStore(pending)) true else {
                        val fromPanel = req.method == "GET" && then == Then.QR && pending.shown != null && pending.shown == onScreen()
                        try {
                            onSignedIn(auth, r)
                        } catch (t: Throwable) {
                            AuthLog.w("storing the token failed", t)
                            val why = (t as? SignInNotStored)?.let { T("auth.page.key_store", "problem" to (it.message ?: "")) }
                            return page(500, "Internal Server Error", T("auth.page.cant_sign_in"), why ?: T("auth.page.not_stored"), button = back)
                        }
                        stores++
                        if (fromPanel) invitation = runCatching { approval?.won(req, auth) }.getOrNull()
                        false
                    }
                }
                if (late) {
                    AuthLog.i("A sign-in finished after another one was saved: not stored")
                    tokens.revoke(auth) // best effort: the session it made in Home Assistant isn't used
                    return alreadySignedIn()
                }
                AuthLog.i("Signed in (refresh token stored)")
                invitation?.let { return it }
                if (then == Then.SETUP) return backToSetup()
                if (then == Then.KILN) return kilnDone()
                page(200, "OK", T("auth.page.done.title"), T("auth.page.done.body"), Look.DONE,
                    tile = haTile(pending.haBase, dot = true), footHtml = MANAGE_FOOT)
            }
            is TokenResult.Error -> {
                AuthLog.w("code exchange failed: ${r.code} (${r.httpStatus})")
                when {
                    r.isInvalidCode -> expired(then)
                    r.httpStatus <= 0 && base is LocalRoute.NoAddressYet -> page(502, "Bad Gateway", T("auth.page.unreachable"),
                        noAddressYet(esc(base.name), pending.then), button = back)
                    r.httpStatus <= 0 -> page(502, "Bad Gateway", T("auth.page.unreachable"),
                        unreachable(esc(pending.haBase), pending.then), button = back)
                    else -> page(502, "Bad Gateway", T("auth.page.cant_sign_in"),
                        T("auth.page.refused", "code" to esc(r.code), "again" to again), button = back)
                }
            }
        }
    }

    /** What the Thread QR code opens (#63): who must sign in, and why it's safe. */
    private fun threadLanding(): Response {
        val join = thread ?: return page(404, "Not Found", T("auth.page.not_found.title"), T("auth.page.not_found.body"))
        if (!join.armed()) return notWaiting()
        haBase() ?: return notFoundHa()
        return page(
            200, "OK", T("auth.thread.page.title"), T("auth.thread.page.body"), Look.START,
            tile = infoTile(T("auth.thread.page.admin")),
            button = button(T("auth.page.continue"), THREAD_CONTINUE),
            foot = T("auth.thread.page.foot"),
        )
    }

    private fun notWaiting() = page(409, "Conflict", T("auth.thread.page.not_waiting"), T("auth.thread.page.not_waiting.body"))

    /** The panel hasn't found [name] yet: wait, then start again where [then] began. One whole sentence each. */
    private fun noAddressYet(name: String, then: Then) = when (then) {
        Then.QR -> T("auth.page.no_address.qr", "name" to name)
        Then.SETUP -> T("auth.page.no_address.setup", "name" to name)
        Then.KILN -> T("auth.page.no_address.kiln", "name" to name)
    }

    /** The panel couldn't reach [base]: check the network, then start again where [then] began. */
    private fun unreachable(base: String, then: Then) = when (then) {
        Then.QR -> T("auth.page.unreachable.qr", "address" to base)
        Then.SETUP -> T("auth.page.unreachable.setup", "address" to base)
        Then.KILN -> T("auth.page.unreachable.kiln", "address" to base)
    }

    /** [then] null: the panel no longer knows where this sign-in started, so the page names every start. */
    private fun expired(then: Then? = Then.QR) = page(400, "Bad Request", T("auth.page.expired.title"),
        when (then) {
            Then.QR -> T("auth.page.expired.qr")
            Then.SETUP -> T("auth.page.again.setup")
            Then.KILN -> T("auth.page.again.kiln")
            null -> T("auth.page.expired.unknown")
        },
        button = if (then == Then.SETUP) backToSetupButton() else "", foot = T("auth.page.expired.foot"))
        .let { Response(it.status, it.reason, it.headers, it.body, ranOut = true) }

    /**
     * Signed in from Kiln (`then=kiln`): Kiln opened this window and moves on by itself when the panel reports the
     * sign-in, so the window closes. A browser that won't let a script close it shows the one line, and nothing
     * about other tabs. The CSP allows that one script by its hash.
     */
    private fun kilnDone(): Response {
        val r = page(200, "OK", T("auth.page.kiln.title"), T("auth.page.kiln.body") + "<script>$CLOSE</script>", Look.DONE)
        return Response(r.status, r.reason, r.headers + ("Content-Security-Policy" to "${r.headers["Content-Security-Policy"]}; script-src '$CLOSE_HASH'"), r.body)
    }

    /**
     * Signed in from the setup page: back to it, at the step after Home Assistant. HA sent the browser here from
     * another site, so a redirect would still be cross-site and the setup page's Strict cookie wouldn't go with
     * it. A page that reloads to the setup page is same-site.
     */
    private fun backToSetup() = Response(
        200, "OK",
        mapOf("Content-Type" to "text/html; charset=utf-8", "Cache-Control" to "no-store") + PageShell.securityHeaders(formAction = "'none'"),
        PageShell.document(PageShell.PRODUCT_NAME, "", """<meta http-equiv="refresh" content="0;url=$SETUP_RETURN">""").toByteArray(Charsets.UTF_8),
    )

    private fun threadStart(req: Request): Response {
        val join = thread ?: return page(404, "Not Found", T("auth.page.not_found.title"), T("auth.page.not_found.body"))
        if (!join.armed()) return notWaiting()
        val ha = haBase()?.let(OAuth::trimBase) ?: return notFoundHa()
        val host = OAuth.sanitizeHost(req.headers["host"])
            ?: return page(400, "Bad Request", T("auth.page.cant_sign_in"), T("auth.page.wrong_address"))
        val clientId = OAuth.clientId(host)
        val redirect = "http://$host${ThreadJoin.CALLBACK}"
        val sign = states.create(clientId, redirect, ha, PendingSignIn.PURPOSE_THREAD)
        return Response(
            302, "Found",
            mapOf("Location" to OAuth.authorizeUrl(ha, clientId, redirect, sign.state, sign.codeChallenge), "Cache-Control" to "no-store",
                "Content-Type" to "text/plain; charset=utf-8"),
            T("auth.page.redirecting").toByteArray(),
        )
    }

    private fun threadCallback(req: Request): Response {
        val join = thread ?: return page(404, "Not Found", T("auth.page.not_found.title"), T("auth.page.not_found.body"))
        val q = req.query
        q["error"]?.let { err ->
            return page(400, "Bad Request", T("auth.page.canceled"), T("auth.page.ha_answered", "error" to esc(err), "again" to T("auth.page.again.qr")))
        }
        val pending = states.consume(q["state"], PendingSignIn.PURPOSE_THREAD)
            ?: return expired()
        // Closed on the panel, or timed out, since this sign-in started: don't join after all.
        if (!join.armed()) return page(409, "Conflict", T("auth.thread.page.not_waiting"), T("auth.thread.page.stopped"))
        val code = q["code"]?.takeIf { it.isNotEmpty() }
            ?: return page(400, "Bad Request", T("auth.page.cant_sign_in"), T("auth.page.no_response", "again" to T("auth.page.again.qr")))
        val base = exchangeBase(pending.haBase)
        return when (val r = tokens.exchangeCode(base.url, pending.clientId, code, pending.codeVerifier)) {
            is TokenResult.Ok -> {
                val rt = r.refreshToken
                    ?: return page(502, "Bad Gateway", T("auth.page.cant_sign_in"), T("auth.page.no_session"))
                val o = join.onGrant(StoredAuth(base.url, pending.clientId, rt), r)
                if (o.ok) page(200, "OK", o.title, esc(o.text), Look.DONE, tile = o.network?.let { networkTile(it, o.channel) }.orEmpty(),
                    footHtml = MANAGE_FOOT)
                else page(502, "Bad Gateway", o.title, esc(o.text))
            }
            is TokenResult.Error -> {
                AuthLog.w("thread: code exchange failed: ${r.code} (${r.httpStatus})")
                if (r.isInvalidCode) expired()
                else page(502, "Bad Gateway", T("auth.page.cant_sign_in"),
                    T("auth.page.refused", "code" to esc(r.code), "again" to T("auth.page.again.qr")))
            }
        }
    }

    /**
     * Where a sign-in started at [started] trades its code, and the base its token is stored for: [started], or the
     * address discovery found for its `.local` name ([reach]). That is the base the dashboard loads from
     * (KioskPrefs.haBase), so the stored sign-in is for it ([StoredAuth.isFor]) and its refreshes go the same way.
     * client_id and redirect_uri stay the panel's own: Home Assistant checks them against the authorize request, not
     * against the address it is reached at.
     *
     * While discovery hasn't found the address yet, this waits for it up to [addressWaitMs]; then the base as started,
     * which works if Android resolves the name after all ([LocalRoute.NoAddressYet], for the failure page to name).
     */
    private fun exchangeBase(started: String): LocalRoute {
        val until = System.nanoTime() + addressWaitMs * 1_000_000
        while (true) {
            when (val r = reach(started)) {
                is LocalRoute.ByAddress -> {
                    AuthLog.i("Reaching ${r.name} at ${r.address} for the sign-in")
                    return LocalRoute.ByAddress(OAuth.trimBase(r.url), r.name, r.address)
                }
                is LocalRoute.NoAddressYet -> if (System.nanoTime() >= until) {
                    AuthLog.w("No address for ${r.name} yet: trading the sign-in at the name")
                    return LocalRoute.NoAddressYet(started, r.name)
                }
                else -> return LocalRoute.AsSet(started)
            }
            try { Thread.sleep(ADDRESS_POLL_MS) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); return LocalRoute.AsSet(started) }
        }
    }

    // ------------------------------------------------------------------ HTTP plumbing

    private fun readRequest(input: InputStream): Request? {
        val head = ByteArrayOutputStream()
        var matched = 0
        val end = byteArrayOf('\r'.code.toByte(), '\n'.code.toByte(), '\r'.code.toByte(), '\n'.code.toByte())
        while (matched < 4) {
            val b = input.read()
            if (b < 0) return null
            head.write(b)
            matched = if (b.toByte() == end[matched]) matched + 1 else if (b.toByte() == end[0]) 1 else 0
            if (head.size() > 16 * 1024) throw IOException("request head too large")
        }
        val lines = head.toString("ISO-8859-1").split("\r\n")
        val parts = lines.first().split(' ')
        if (parts.size < 2) return null
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) {
            val i = l.indexOf(':')
            if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        val target = try { URI(parts[1]) } catch (_: Exception) { return Request(parts[0], "?", emptyMap(), headers) }
        val body = if (parts[0] == "POST" && target.rawPath == PanelApproval.PATH) {
            val length = headers["content-length"]?.toIntOrNull()?.takeIf { it in 1..128 } ?: return null
            ByteArray(length).also { java.io.DataInputStream(input).readFully(it) }
        } else ByteArray(0)
        return Request(parts[0], target.rawPath ?: "/", OAuth.parseQuery(target.rawQuery), headers, body = body)
    }

    private fun write(out: OutputStream, r: Response) {
        val sb = StringBuilder("HTTP/1.1 ${r.status} ${r.reason}\r\n")
        for ((k, v) in r.headers) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("Content-Length: ").append(r.body.size).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
        out.write(r.body)
        out.flush()
    }

    companion object {
        /** How often [exchangeBase] looks for a `.local` Home Assistant's address while it waits. */
        private const val ADDRESS_POLL_MS = 200L

        /** On [CONTINUE]: [onScreen] of the code it was scanned from. */
        private const val SHOWN = "c"

        /** The sign-in and Thread pages' "Continue to Home Assistant": the redirect to HA's sign-in. */
        const val CONTINUE = "/signin/continue"
        const val THREAD_CONTINUE = "/thread/continue"

        /** `[CONTINUE]?then=setup`: the setup page's sign-in, which comes back to it (#453). */
        const val THEN_SETUP = "setup"

        /** `[CONTINUE]?then=kiln`: Kiln's sign-in, in a window Kiln opened, which closes when it is done. */
        const val THEN_KILN = "kiln"

        const val CLOSE = "window.close()"
        val CLOSE_HASH = "sha256-" + java.util.Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(CLOSE.toByteArray()))

        /** Where a sign-in from the setup page ends: the page, which carries on after Home Assistant. */
        const val SETUP_RETURN = "/setup#signed-in"

        /** The cookies that bind a setup page's sign-in to its browser: this and its slot, holding the sign-in's state. */
        const val HANDOFF = "gw_signin_"

        /** What [OAuth.randomState] makes. Anything else is no state, and never reaches the store or a header. */
        private val STATE = Regex("^[A-Za-z0-9_-]{1,64}$")
        private val BINDING = Regex("^$HANDOFF[0-9]{1,2}$")

        /** The binding cookies the browser sent, by name. */
        private fun bindings(req: Request): List<Pair<String, String>> =
            req.headers["cookie"]?.split(';').orEmpty().map { it.trim().split('=', limit = 2) }
                .filter { it.size == 2 && BINDING.matches(it[0]) }.map { it[0] to it[1] }

        private fun backToSetupButton() = """<a class="btn" href="/setup">${esc(T("auth.page.back_to_setup"))}</a>"""

        fun esc(s: String) = PageShell.esc(s)

        private fun host(base: String) = base.substringAfter("://").substringBefore("/").substringBefore(":")

        fun haTile(base: String, dot: Boolean = false) = """<div class="tile"><span class="ic"><svg viewBox="0 0 24 24" width="18" height="18" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round"><path d="M4 11.5 12 4.5l8 7V20h-5.5v-5.5h-5V20H4z"/></svg></span><div><small>Home Assistant</small>${esc(host(base))}</div>${if (dot) "<i class=\"ok\"></i>" else ""}</div>"""

        fun infoTile(html: String) = """<div class="tile info"><span class="ii">i</span><div class="txt">$html</div></div>"""

        fun networkTile(name: String, channel: Int?) =
            """<div class="tile"><i class="ok lead"></i><div><small>${esc(T("auth.thread.page.network"))}</small>${esc(name)}${channel?.let { " · " + esc(T("auth.thread.page.channel", "channel" to it)) } ?: ""}</div></div>"""

        fun button(label: String, href: String) = """<a class="btn" href="$href">${esc(label)} <span aria-hidden="true">↗</span></a>"""

        /**
         * One QR-code page (#63), drawn by the shell every page on the panel shares ([PageShell]). [text]
         * is HTML (escape what comes from outside). Done pages have no button; errors say the one fix on the
         * panel. [footHtml] is HTML under the button (a done page's way on to the Manage page).
         */
        fun page(
            status: Int, reason: String, title: String, text: String, look: Look = Look.PROBLEM,
            tile: String = "", button: String = "", foot: String = "", footHtml: String = "",
        ): Response {
            val html = PageShell.qrPage(PageShell.PRODUCT_NAME, title, text, look, tile, button, foot, footHtml,
                headerRight = PageShell.HEADER_SLOT)
            return Response(status, reason, mapOf("Content-Type" to "text/html; charset=utf-8", "Cache-Control" to "no-store") +
                PageShell.securityHeaders(formAction = "'none'"), html.toByteArray(Charsets.UTF_8))
        }

        /** Under a done page: the Manage page is the next place to go. */
        val MANAGE_FOOT: String get() = """<a href="/">${esc(T("auth.page.manage"))}</a>"""
    }
}
