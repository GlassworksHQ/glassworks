/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
import dev.glassworks.auth.FrontendUrls
import dev.glassworks.engine.vitro.data.HaToken
import java.util.concurrent.atomic.AtomicReference

/**
 * What a page does about the panel's sign-in that its connection can't ([dev.glassworks.engine.vitro.data.HaWsTransport]
 * waits out a token it can't get for now, and hands off one Home Assistant refuses):
 *
 * - The panel signed in again, as another user or the same one anew ([Watch]): a connection authenticated with the old
 *   sign-in would run on as the old user, with the old user's dashboards, visibility and admin rights, until it
 *   dropped. The page connects again instead, as HA's page loads again after a sign-in.
 * - A hand-off to the sign-in while the panel is still signed in ([afterHandoff]): Home Assistant refused even a fresh
 *   token. The panel's sign-in screen shows only when it is signed out, and the core loads nothing until then, so
 *   without a retry the page would stay frozen on its last states for good.
 *
 * Main thread, but [Watch].
 */
internal class VitroSignIn(private val main: Handler) {
    /** The sign-in one client's tokens came from ([HaToken.Ok.signIn]): the first token's. Any thread. */
    class Watch {
        private val first = AtomicReference<Long?>(null)

        /** True when [token] belongs to another sign-in than the client's first token. */
        fun changed(token: HaToken.Ok): Boolean {
            first.compareAndSet(null, token.signIn)
            return first.get() != token.signIn
        }
    }

    /** The wait before the next retry ([afterHandoff]); 0 until the first. */
    private var retryMs = 0L
    private var pending: Runnable? = null

    /**
     * The page handed off to the sign-in. Unless [tokens] says the panel is signed out (its sign-in screen shows then,
     * and loads the page itself), [retry] runs after a wait: [FIRST_RETRY_MS] at first, doubling each time up to
     * [MAX_RETRY_MS] until a connection comes up ([connected]). Each retry costs Home Assistant a refused login, which
     * its IP ban counts, so it isn't hurried.
     */
    fun afterHandoff(tokens: (force: Boolean, done: (HaToken) -> Unit) -> Unit, retry: () -> Unit) {
        tokens(false) { t -> if (t !is HaToken.SignedOut && t !is HaToken.Denied) main.post { schedule(retry) } }
    }

    private fun schedule(retry: () -> Unit) {
        cancel()
        val wait = if (retryMs == 0L) FIRST_RETRY_MS else retryMs
        retryMs = (wait * 2).coerceAtMost(MAX_RETRY_MS)
        pending = Runnable { pending = null; retry() }.also { main.postDelayed(it, wait) }
    }

    /** A connection came up: no retry is owed, and the next hand-off waits the first wait again. */
    fun connected() {
        cancel()
        retryMs = 0L
    }

    /** No retry runs (the page is gone). */
    fun cancel() {
        pending?.let(main::removeCallbacks)
        pending = null
    }

    companion object {
        /** The first wait after a hand-off while still signed in. */
        const val FIRST_RETRY_MS = 15_000L

        /** The longest wait between retries. */
        const val MAX_RETRY_MS = 5 * 60_000L

        /**
         * Wraps [provider] for one client of [origin]: drops tokens for another origin, drops replacement tokens before
         * they reach [warm] or the transport, drops stale [HaToken.SignedOut] answers whose sign-in number is no longer
         * current, and publishes valid `(origin, token, signIn)` sessions.
         */
        fun clientTokens(
            origin: String,
            provider: (Boolean, (HaToken) -> Unit) -> Unit,
            tokenAllowed: () -> Boolean,
            onWithheld: () -> Unit,
            onMovedAway: () -> Unit,
            isCurrent: () -> Boolean,
            signInNumber: (() -> Long)?,
            watch: Watch? = null,
            clientSignIn: Long? = null,
            warm: WarmStart,
            onValid: (token: String, signIn: Long) -> Unit,
            onClearSession: () -> Unit,
            onSignInChanged: () -> Unit,
            onSignedOut: (signIn: Long?) -> Unit,
            onDenied: (signIn: Long?) -> Unit = {},
        ): (Boolean, (HaToken) -> Unit) -> Unit = { force, done ->
            if (!tokenAllowed()) {
                onWithheld()
                done(HaToken.Withheld("another origin than the panel's"))
            } else {
                provider(force) given@{ result ->
                    if (!tokenAllowed()) {
                        onMovedAway()
                        done(HaToken.SignedOut("the panel moved to another Home Assistant"))
                        return@given
                    }
                    if (result is HaToken.Ok) {
                        val wrong = if (clientSignIn != null) {
                            result.signIn != clientSignIn || (signInNumber != null && result.signIn != signInNumber.invoke())
                        } else {
                            watch?.changed(result) == true || (signInNumber != null && result.signIn != signInNumber.invoke())
                        }
                        if (wrong) {
                            if (isCurrent()) { onClearSession(); warm.token(null, null); onSignInChanged() }
                            done(HaToken.Transient("sign_in_changed", result.signIn))
                            return@given
                        }
                        if (isCurrent()) {
                            onValid(result.token, result.signIn)
                            warm.token(result.token, result.signIn)
                        }
                    } else if ((result is HaToken.SignedOut || result is HaToken.Denied) && isCurrent()) {
                        val sn = when (result) {
                            is HaToken.SignedOut -> result.signIn
                            is HaToken.Denied -> result.signIn
                            else -> null
                        }
                        val stale = (clientSignIn != null && sn != null && sn != clientSignIn) ||
                            (signInNumber != null && sn != null && sn != signInNumber.invoke())
                        if (stale) {
                            done(HaToken.Transient("sign_in_changed", sn))
                            return@given
                        }
                        warm.token(null, null)
                        onClearSession()
                        if (result is HaToken.SignedOut) onSignedOut(sn) else onDenied(sn)
                    }
                    done(result)
                }
            }
        }
    }

    /**
     * The tokens Home Assistant refused on the page's earlier clients. A retry ([afterHandoff]) makes a new client, and
     * its transport remembers no refusal: it sent the panel's cached token again, the one HA had just refused, then a
     * refreshed one. Each refused login counts toward HA's `ip_ban`. Any thread.
     */
    class Refused {
        private val lock = Any()
        private val refused = LinkedHashSet<String>()

        private fun isRefused(token: String) = synchronized(lock) { token in refused }

        /** Forgets every refusal: a load that isn't a sign-in retry (the panel may have signed in again since). */
        fun forget() = synchronized(lock) { refused.clear() }

        /** One client's view of [Refused]: [wrap] its token provider, and tell it how the client's sign-in went. */
        inner class Client {
            /**
             * The tokens this client was given since it last signed in: refused, all of them, if it hands off. The last
             * [MAX_REFUSED] only: a client that stays connected is given a new token about every 30 minutes (its
             * keep-alive asks every 30 s), and nothing would clear them until it reconnects.
             */
            private val handed = LinkedHashSet<String>()

            /** How many tokens this client holds on to (tests). */
            internal val handedCount: Int get() = synchronized(lock) { handed.size }

            /** The refresh [wrap] asked for in place of a refused token, until the client signs in. */
            @Volatile private var replacement: HaToken? = null

            /**
             * [provider], for this client: a token HA refused is asked for again with force, so a retry sends a fresh
             * one, not the refused one. The transport's own forced refresh after a refusal of that replacement gets the
             * replacement again, so it hands off at once: one refused login per retry. A refresh that can only give a
             * refused token again (the sign-in has no other) is still given: HA may let it in now (it refused a valid
             * one while its auth was unsettled), and a page that never sent it would never connect again.
             */
            fun wrap(provider: (Boolean, (HaToken) -> Unit) -> Unit): (Boolean, (HaToken) -> Unit) -> Unit = { force, done ->
                val again = replacement
                if (force && again != null) {
                    done(again)
                } else {
                    provider(force) { t ->
                        if (force || t !is HaToken.Ok || !isRefused(t.token)) {
                            give(t, done)
                        } else {
                            provider(true) { r ->
                                if (r is HaToken.Ok) replacement = r
                                give(r, done)
                            }
                        }
                    }
                }
            }

            private fun give(t: HaToken, done: (HaToken) -> Unit) {
                if (t is HaToken.Ok && t.token.isNotEmpty()) synchronized(lock) {
                    handed.remove(t.token) // the latest last
                    handed += t.token
                    while (handed.size > MAX_REFUSED) handed.remove(handed.first())
                }
                done(t)
            }

            /** Home Assistant let the client in: nothing is refused any more. */
            fun signedIn() {
                replacement = null
                synchronized(lock) { handed.clear(); refused.clear() }
            }

            /** Home Assistant refused the client's sign-in: every token it was given since it last signed in. */
            fun handedOff() {
                replacement = null
                synchronized(lock) {
                    refused += handed
                    handed.clear()
                    while (refused.size > MAX_REFUSED) refused.remove(refused.first())
                }
            }
        }

        private companion object {
            const val MAX_REFUSED = 8
        }
    }
}

/**
 * Which Home Assistant the panel's token is for: the origin of the dashboard the panel is set to, as the app loads from
 * it ([FrontendUrls.originOf]), so also a host java.net.URI reads none from (`home_assistant`, an IDN).
 */
internal object PanelOrigin {
    fun of(url: String?): String? = url?.takeIf { it.isNotBlank() }?.let(FrontendUrls::originOf)

    /** True when [a] and [b] are on one origin; false when either has none that can be read. */
    fun same(a: String?, b: String?): Boolean = of(a)?.let { it == of(b) } == true

    /**
     * Whether the panel's token may go to [origin] for a panel set to [dashboard] and signed in at [signedInBase]
     * (HaAuth's: the Home Assistant the token was issued by). Only to the dashboard's origin, and only to the sign-in's
     * too: the two are written apart (the dashboard as typed, an IDN or `home_assistant` host; the sign-in's base as HA
     * answered), and the legacy build's dashboard is the test hold's while it lasts (Clarity's fake), not the panel's
     * Home Assistant. A panel set to none has no Home Assistant yet to tell apart, and one not signed in has no token to
     * give. One whose dashboard's origin can't be read gives the token to no origin (fail closed).
     */
    fun tokenAllowed(dashboard: String?, origin: String?, signedInBase: String? = null): Boolean =
        (dashboard.isNullOrBlank() || same(dashboard, origin)) && (signedInBase.isNullOrBlank() || same(signedInBase, origin))
}
