/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.i18n.Catalog
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor

private val T = Catalog("auth")

/**
 * "Join Home Assistant's Thread network" (GitHub issue #1): the panel gets the active dataset of HA's
 * preferred Thread network by itself, so nobody copies the dataset by hand. Pure JVM (ThreadJoinTest).
 *
 * HA's Thread websocket commands are admin-only ([HaThreadClient]), and the panel's own sign-in is
 * often a non-admin dashboard user. So:
 * 1. [start] first tries the panel's own sign-in ([panelToken]). If that works (an admin), done.
 * 2. Otherwise the panel shows a QR code for `http://<panel>:8099/thread` and [arm]s for [armMs].
 *    An administrator scans it and signs in to HA on their phone (the same OAuth flow as the panel's
 *    sign-in, [SignInServer]). [onGrant] gets the one-off tokens, fetches the dataset with the access
 *    token, and **revokes the refresh token straight away**, whatever happened: the panel keeps no
 *    admin credentials.
 * 3. The dataset goes to [deliver] (RadioController: the root helper's dataset hand-off, then
 *    *Thread router* mode). It is never logged or shown.
 */
class ThreadJoin(
    private val client: HaThreadClient,
    private val tokens: HaTokenClient,
    /** HA's base URL the panel uses, null while unknown. */
    private val haBase: () -> String?,
    /** The panel's own access token (HaAuth.accessToken), or null when it isn't signed in. */
    private val panelToken: (done: (String?) -> Unit) -> Unit,
    /** Where background work runs (fetches block on the network). */
    private val exec: Executor,
    private val armMs: Long = 10 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * The base the panel's own sign-in is for (StoredAuth.haBase). Its token goes only there: [haBase] can be an
     * address discovery found (#449), which another device on the network could have answered with.
     */
    private val tokenBase: () -> String? = haBase,
) {
    sealed class State {
        object Idle : State() { override fun toString() = "Idle" }
        object Working : State() { override fun toString() = "Working" }
        /** Waiting for an administrator to scan the QR code (until [until], clock ms). */
        class NeedsAdmin(val until: Long, val why: String) : State() { override fun toString() = "NeedsAdmin($why)" }
        /** [revoked]: false when the one-off administrator sign-in couldn't be deleted (HA unreachable). */
        class Joined(val networkName: String, val revoked: Boolean = true) : State() {
            override fun toString() = "Joined($networkName${if (revoked) "" else ", sign-in not revoked"})"
        }
        /**
         * [reason] in English: the Thread join sensor's state and the log's (docs/i18n.md). [shown]: the same in the
         * panel's language, for a reason the panel words itself; null for one the radio or Home Assistant gave.
         */
        class Failed(val reason: String, val shown: (() -> String)? = null) : State() { override fun toString() = "Failed($reason)" }
    }

    /** Hands the dataset to the radio; returns null when accepted, [NOT_WANTED], or else why not. Set by the service. */
    @Volatile var deliver: ((ThreadFetch.Ok) -> String?)? = null

    @Volatile var state: State = State.Idle
        private set

    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()

    /** Bumped by every [start] and [onGrant]: a result from an older attempt is dropped. */
    private var attempt = 0
    fun addListener(l: (State) -> Unit) { listeners += l }
    fun removeListener(l: (State) -> Unit) { listeners -= l }

    private fun set(s: State) {
        state = s
        AuthLog.i("Thread join: $s")
        listeners.forEach { runCatching { it(s) } }
    }

    /** True while `/thread` may start an administrator sign-in. */
    fun armed(): Boolean = (state as? State.NeedsAdmin)?.let { clock() < it.until } == true

    /** Shows the QR route for [armMs] (the panel is showing the QR code); not while a fetch runs. */
    @Synchronized
    fun arm(why: String = "an administrator's sign-in is needed") {
        if (state is State.Working) return
        needsAdmin(why)
    }

    /** A fetch ended needing an administrator: offer the QR route for [armMs]. */
    private fun needsAdmin(why: String) = set(State.NeedsAdmin(clock() + armMs, why))

    /** Stops offering the QR route (the QR code went away). */
    @Synchronized
    fun disarm() {
        if (state is State.NeedsAdmin) set(State.Idle)
    }

    /**
     * Tries the panel's own sign-in; ends in [State.Joined], [State.NeedsAdmin] (armed: show the QR
     * code) or [State.Failed]. No-op while a fetch is running.
     */
    fun start() {
        val mine = synchronized(this) {
            if (state is State.Working) return
            set(State.Working)
            ++attempt
        }
        val base = haBase()
        if (base == null) { set(State.Failed("Home Assistant's address isn't known yet") { T("auth.thread.no_address") }); return }
        val signedInTo = tokenBase()
        if (signedInTo != null && OAuth.origin(signedInTo) != OAuth.origin(base)) {
            needsAdmin("the panel's sign-in is for another Home Assistant address")
            return
        }
        // Applies a result only if no newer attempt (another start, or an admin's sign-in) came since.
        fun current(apply: () -> Unit) = synchronized(this) { if (attempt == mine) apply() }
        panelToken { token ->
            if (token == null) { current { needsAdmin("the panel isn't signed in to Home Assistant") }; return@panelToken }
            exec.execute {
                val r = fetch(base, token)
                current {
                    when (r) {
                        is ThreadFetch.Ok -> finish(r)
                        ThreadFetch.NotAdmin -> needsAdmin("the panel's Home Assistant user isn't an administrator")
                        is ThreadFetch.NoPreferred -> set(State.Failed(noPreferred(r)) { noPreferredText(r) })
                        is ThreadFetch.Failed -> set(State.Failed(r.reason))
                    }
                }
            }
        }
    }

    /** What the phone sees after `/thread/callback`. */
    data class Outcome(val ok: Boolean, val title: String, val text: String, val network: String? = null, val channel: Int? = null)

    /**
     * `/thread/callback` exchanged the code: fetch with these one-off tokens, then revoke them.
     * Runs on the sign-in server's connection thread (blocks for the fetch).
     */
    fun onGrant(auth: StoredAuth, grant: TokenResult.Ok): Outcome {
        synchronized(this) { attempt++; set(State.Working) }
        var revoked = false
        val r = try {
            fetch(auth.haBase, grant.accessToken)
        } finally {
            // The panel keeps no administrator credentials: revoke now, whatever happened.
            revoked = tokens.revoke(auth)
            if (revoked) AuthLog.i("Thread join: one-off sign-in revoked")
            else AuthLog.w("Thread join: couldn't revoke the one-off sign-in (Home Assistant not reachable)")
        }
        // The page's words are the panel's language; the state's reason stays as the log and the Thread join sensor say it.
        fun notRevoked(text: String) = if (revoked) text else "$text ${T("auth.thread.not_revoked")}"
        return when (r) {
            is ThreadFetch.Ok -> {
                val err = finish(r, revoked)
                if (err == null) Outcome(true,
                    if (r.networkName.isEmpty()) T("auth.thread.joining.yours") else T("auth.thread.joining", "network" to r.networkName),
                    notRevoked(T("auth.thread.joining.body")),
                    network = r.networkName.ifEmpty { null }, channel = r.channel)
                else if (err == NOT_WANTED) Outcome(false, T("auth.thread.page.not_waiting"), notRevoked(T("auth.thread.page.stopped")))
                else Outcome(false, T("auth.thread.failed"), notRevoked(err))
            }
            ThreadFetch.NotAdmin -> {
                needsAdmin("the user who signed in isn't an administrator")
                Outcome(false, T("auth.thread.admin_needed"), T("auth.thread.admin_needed.body"))
            }
            is ThreadFetch.NoPreferred -> { set(State.Failed(noPreferred(r)) { noPreferredText(r) }); Outcome(false, T("auth.thread.none"), noPreferredText(r)) }
            is ThreadFetch.Failed -> { set(State.Failed(r.reason)); Outcome(false, T("auth.thread.failed"), r.reason.replaceFirstChar { it.uppercase() } + ".") }
        }
    }

    /** [HaThreadClient.fetchPreferred], with any unexpected exception as [ThreadFetch.Failed]. */
    private fun fetch(base: String, token: String): ThreadFetch = try {
        client.fetchPreferred(base, token)
    } catch (e: RuntimeException) {
        // The class only: a client's message (or the trace's) can carry the frame it sent, token included.
        AuthLog.w("Thread join: fetch failed (${e.javaClass.simpleName})")
        ThreadFetch.Failed("unexpected error (${e.javaClass.simpleName})")
    }

    /** Delivers the dataset; returns null when accepted. */
    private fun finish(r: ThreadFetch.Ok, revoked: Boolean = true): String? {
        val d = deliver
        val err = if (d == null) "the panel's radio isn't running" else d(r)
        set(when (err) { null -> State.Joined(r.networkName, revoked); NOT_WANTED -> State.Idle; else -> State.Failed(err) })
        return err
    }

    /** [noPreferred] for a person to read, in the panel's language. */
    private fun noPreferredText(r: ThreadFetch.NoPreferred) =
        if (r.known == 0) T("auth.thread.none.yet") else T("auth.thread.none.preferred", "count" to r.known)

    private fun noPreferred(r: ThreadFetch.NoPreferred) =
        if (r.known == 0) "Home Assistant has no Thread network yet (Settings → Devices & services → Thread)"
        else "Home Assistant knows ${r.known} Thread network${if (r.known == 1) "" else "s"} but none is preferred (Settings → Devices & services → Thread)"

    companion object {
        /** [deliver]'s answer when somebody has picked something else for the radio meanwhile: the join ends without a word. */
        const val NOT_WANTED = "not-wanted"

        const val PATH = "/thread"
        const val CALLBACK = "/thread/callback"

        /** The URL the QR code shows. */
        fun url(panelIp: String?): String = "http://${panelIp ?: "<panel-ip>"}:${OAuth.SIGNIN_PORT}$PATH"

        /** One line for the panel's status (ESPHome sensor, setup screen, settings menu). */
        fun describe(s: State, now: Long = System.currentTimeMillis()): String = when (s) {
            State.Idle -> "Not started"
            State.Working -> "Getting the Thread network from Home Assistant…"
            is State.NeedsAdmin ->
                if (now < s.until) "Scan the QR code on the panel and sign in as a Home Assistant administrator (${s.why})"
                else "The QR code expired; start again"
            is State.Joined -> "Joining ${s.networkName.ifEmpty { "Home Assistant's Thread network" }} as a Thread router"
            is State.Failed -> "Couldn't join: ${s.reason}"
        }
    }
}
