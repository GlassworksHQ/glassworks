/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.page

import android.os.SystemClock
import android.util.Log
import dev.glassworks.KioskPrefs
import dev.glassworks.SignInNotStored
import dev.glassworks.auth.AuthRedirectGuard
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.auth.HaAuth
import dev.glassworks.auth.HaTokenClient
import dev.glassworks.auth.PanelSignIn
import dev.glassworks.pocket.HomeNetwork
import dev.glassworks.pocket.Where
import dev.glassworks.web.LocalName
import org.json.JSONObject

/**
 * The app's Home Assistant sign-in, for the page an activity shows: which of its loads carry `external_auth=1`, the
 * access token Home Assistant's frontend asks for, and signing in on Home Assistant's own login page (#633). Every
 * activity with a page uses this one, so what decides who gets a token is in one place.
 *
 * Called on the main thread, but for the answers [HaAuth] gives on its own thread, which reach [host] through
 * [Host.post].
 */
internal class PageAuth(private val prefs: KioskPrefs, private val host: Host) {

    /** The activity around the page. */
    interface Host {
        /** Runs [block] on the main thread, later. The activity may be gone by then ([alive]). */
        fun post(block: () -> Unit)

        /** False once the activity is destroyed. */
        val alive: Boolean

        /** The page won't say that it's drawn, for [reason] (the log's words): stop covering it. */
        fun stopWaiting(reason: String)

        /** Home Assistant's login page sent the page back, to [url], and the app trades its code now: cover the page. */
        fun signInFinishing(url: String)

        /** That sign-in failed: show [loginPage], Home Assistant's login page for a new one (null: no address known). */
        fun signInFailed(loginPage: String?)
    }

    /**
     * Pocket's home the page was opened for ([KioskPrefs.homeId]), null on a wall panel: whose tokens it gets, and whose a
     * sign-in on it is. The activity says when it opens a page ([pageOpened]).
     */
    @Volatile var home: String? = null
        private set

    /** The sign-in number when the current page opened or loaded; stale messages from an earlier sign-in are ignored. */
    @Volatile var signInNumber: Long = HaAuth.signInGeneration
        private set

    /** True while the user chose "Use another account" over a denied sign-in: keeps the old sign-in until the new one finishes, without redirecting `/auth/authorize` back to the dashboard. */
    @Volatile var switchingAccount: Boolean = false

    /** A new page, for the home that's open now. */
    fun pageOpened() { home = prefs.homeId; signInNumber = HaAuth.signInGeneration; movedTo = null; loginOn = null; switchingAccount = false }

    /** The page started loading under the current sign-in (panel reload or navigation after sign-in). */
    fun pageLoaded() { signInNumber = HaAuth.signInGeneration }

    /** The page's home is still the open one: what it says may be kept. */
    val current: Boolean get() = home == null || home == prefs.homeId

    /** The page of [asked] is still the one that's up. Another home is open a moment before its page is ([pageOpened]). */
    fun stillUp(asked: String?) = asked == home && current

    /** Breaks `/auth/authorize` → `external_auth=1` bounce loops when HA rejects auth without revoking the token. */
    val redirectGuard = AuthRedirectGuard(clock = SystemClock::elapsedRealtime)

    /** Home Assistant's login page in the app's own page, for a refresh token of the app's own (#633). */
    private val signIn by lazy { if (prefs.pocket) PanelSignIn.pocket(HaAuth.http) else PanelSignIn(HaTokenClient(HaAuth.http)) }

    /** [url] with `external_auth=1` when it's on the signed-in Home Assistant, else as it is. */
    fun externalize(url: String): String =
        if (HaAuth.signedIn && FrontendUrls.sameOrigin(url, HaAuth.signedInBase)) FrontendUrls.withFlag(url) else url

    /** Where someone signs in to the open home anew: its Home Assistant is there now, and no longer where the app has it. */
    private class Moved(val url: String, val where: Where, val plain: Boolean, val replace: String?)
    @Volatile private var movedTo: Moved? = null

    /** The Home Assistant whose login page may be up. */
    val loginBase: String? get() = movedTo?.url ?: prefs.haBase

    /** The network [loginPage] came up on, in Pocket. */
    @Volatile private var loginOn: HomeNetwork? = null

    /** Home Assistant's login page for a new sign-in of the app's own; null while its address isn't known. */
    fun loginPage(): String? = loginBase?.let(::startLogin)

    private fun startLogin(url: String): String {
        loginOn = HaAuth.here()
        return signIn.start(url)
    }

    /** [loginPage] at [url], [where], whose "http://" someone typed if [plain]. Whoever signs in there has the home there from then on; until then nothing of it changes. */
    fun loginPageAt(url: String, where: Where, plain: Boolean, replace: String? = null): String {
        movedTo = Moved(url, where, plain, replace)
        return startLogin(url)
    }

    /** The login page is at a plain http address, and the phone has left the network it came up on: whoever has that address here must not get the password. */
    val lostLogin: Boolean get() = loginBase?.startsWith("http://") == true && !HaAuth.stillOn(loginOn)

    /**
     * For [dev.glassworks.engine.PageHost.redirect]. Once signed in, every top-level HA page gets `external_auth=1`, so
     * the content script installs `window.externalApp` before the frontend starts (also after reloads and redirects).
     */
    fun redirect(url: String): String? {
        // Home Assistant sending the app's own sign-in back: the app takes the code, the page never loads it.
        if (signIn.isCallback(url, loginBase)) {
            finish(url)
            return "about:blank"
        }
        if (!HaAuth.signedIn || switchingAccount) return null
        val base = HaAuth.signedInBase
        return when {
            FrontendUrls.isAuthorizePage(url, base) -> {
                val target = prefs.url.takeIf { it.isNotEmpty() }?.let(::externalize) ?: return null
                if (!redirectGuard.onAuthorizeRedirect()) {
                    Log.w(TAG, "Stopping /auth/authorize redirect loop; letting the sign-in page load")
                    host.post { host.stopWaiting("auth redirect loop") }
                    null
                } else {
                    target
                }
            }
            FrontendUrls.needsFlag(url, base) -> FrontendUrls.withFlag(url)
            else -> null
        }
    }

    /**
     * The code from Home Assistant's login page becomes the app's sign-in, stored as the QR code's is. HaAuth's
     * listener then loads the dashboard. If it fails, [Host.signInFailed] shows a new login page.
     * Called from [redirect], whose `about:blank` the engine queues on the main looper once it returns. The worker
     * starts from a later message, so its outcome always lands after that load and the dashboard is last.
     */
    private fun finish(url: String) {
        val home = home // its page may be closed, and another home open, before Home Assistant answers, or before the next line
        val movedTo = movedTo
        val on = loginOn
        host.post { if (host.alive && stillUp(home)) trade(url, home, movedTo, on) }
    }

    /** The sign-in is [home]'s, whichever is open by the time it's there. The code only goes out [on] the login page's network. */
    private fun trade(url: String, home: String?, movedTo: Moved?, on: HomeNetwork?) {
        host.signInFinishing(url)
        Thread({
            val connection = on?.let { HaAuth.loginConnection(url, it) }
            val failed = if (!HaAuth.stillOn(on) || prefs.homes != null && connection == null) "another_network" else when (val o = signIn.finish(url, connection)) {
                is PanelSignIn.Outcome.Failed -> o.reason
                is PanelSignIn.Outcome.SignedIn -> try {
                    val homes = prefs.homes
                    val how = "Signed in on this panel"
                    when {
                        homes == null || home == null -> { HaAuth.storeSignIn(o.auth, how); null }
                        movedTo == null -> { HaAuth.storeSignIn(o.auth, how, home, on); null }
                        HaAuth.moveHome(home, movedTo.url, o.auth, movedTo.where, movedTo.plain, on, notify = true, replace = movedTo.replace) -> null
                        else -> "address_not_saved"
                    }
                } catch (e: SignInNotStored) {
                    e.message
                }
            }
            if (failed == null) {
                Log.i(TAG, "Signed in on this panel (refresh token stored)")
                return@Thread
            }
            Log.w(TAG, "Sign-in on this panel failed: $failed")
            host.post {
                if (host.alive && stillUp(home)) host.signInFailed(if (lostLogin) null else loginPage())
            }
        }, "panel-signin").apply { isDaemon = true }.start()
    }

    /** Only the signed-in HA origin may ask for tokens. */
    private fun allowed(url: String?, topLevel: Boolean): Boolean =
        topLevel && FrontendUrls.sameOrigin(url, HaAuth.signedInBase)

    /**
     * `externalApp.getExternalAuth` from the page at [url], or from a frame in it ([topLevel] false) →
     * `{success, access_token, expires_in}` (never logged).
     */
    fun accessToken(url: String?, topLevel: Boolean, force: Boolean, reply: (JSONObject) -> Unit) {
        if (!allowed(url, topLevel)) {
            Log.w(TAG, "getExternalAuth${if (prefs.pocket) "" else " from ${url?.let(LocalName::forLog) ?: "no page"}"} refused (not the signed-in Home Assistant)")
            if (topLevel) host.post { host.stopWaiting("external auth refused") }
            reply(JSONObject().put("success", false))
            return
        }
        val asked = home
        HaAuth.accessToken(force, asked) { a ->
            // The page asked at [url]: a token that was given out for the home's other address isn't for whoever is there now.
            val given = if (a is HaAuth.Access.Ok && !HaAuth.stillFor(a, url, asked)) HaAuth.Access.Failed("not_at_home", signedOut = false) else a
            val r = when (given) {
                is HaAuth.Access.Ok -> JSONObject().put("success", true)
                    .put("access_token", given.accessToken)
                    // GeckoView native-message replies go through GeckoBundle, which has no Long:
                    // a Long here fails with "Invalid event data for callback" and the page never hears back.
                    .put("expires_in", given.expiresIn.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt())
                is HaAuth.Access.Failed -> {
                    Log.w(TAG, "getExternalAuth failed: ${given.reason}")
                    // Not over the next home's page, which is on its way: this one is closed.
                    if (stillUp(asked)) redirectGuard.onExternalAuthFailed()
                    host.post { if (stillUp(asked)) host.stopWaiting("external auth failed: ${given.reason}") }
                    JSONObject().put("success", false)
                }
            }
            Log.d(TAG, "getExternalAuth -> success=${r.optBoolean("success")}")
            reply(r)
        }
    }

    /** `externalApp.revokeExternalAuth`: the user logged out in the HA frontend. */
    fun signOut(url: String?, topLevel: Boolean, reply: (JSONObject) -> Unit) {
        if (!allowed(url, topLevel)) { reply(JSONObject().put("success", false)); return }
        HaAuth.signOut("logged out in the frontend") { ok -> reply(JSONObject().put("success", ok)) }
    }

    private companion object {
        const val TAG = "Glassworks"
    }
}
