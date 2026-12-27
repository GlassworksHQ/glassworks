/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.auth

import dev.glassworks.auth.SignInServer.Request
import dev.glassworks.auth.SignInServer.Response
import java.security.MessageDigest

/** One browser that started on the panel and won the sign-in. No grant or browser proof survives a restart. */
internal class PanelApproval(
    private val here: () -> Site?,
    private val window: () -> Window?,
    private val generation: () -> Long,
    private val saved: (StoredAuth) -> Boolean,
    private val waiting: () -> Boolean,
    private val client: (Site, Long, () -> Boolean, () -> Boolean) -> PanelFlow?,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val launch: (() -> Unit) -> Unit = { Thread(it, "setup-add-panel").apply { isDaemon = true; start() } },
) {
    data class Site(val panel: PanelFlow.Panel, val network: Long, val base: String) {
        val host get() = "${panel.address}:${OAuth.SIGNIN_PORT}"
        override fun toString() = "Site(redacted)"
    }

    /** A live setup screen, from the QR code through the three manual steps. Never holds an Activity. */
    class Window(private val changed: (Window) -> Unit) {
        @Volatile var atSteps = false
        @Volatile var notice: Notice? = null
            private set
        fun show(next: Notice?) { notice = next; changed(this) }
    }

    sealed interface Notice {
        object Working : Notice
        class Different(val entry: String) : Notice
    }

    private class Attempt(val site: Site, val screen: Window, val slot: Int, val expires: Long) {
        val proof = OAuth.randomState()
        val cookie = "gw_qr_$slot"
    }

    private class Grant(val attempt: Attempt, val epoch: Long, val start: Long) {
        val cookie = OAuth.randomState()
        val nonce = OAuth.randomState()
        var expires = start + OFFER_MS
        var offer: PanelFlow.Offer? = null
        var state = PanelPage.State.CHECKING
        val accepted get() = when (state) {
            PanelPage.State.WORKING, PanelPage.State.DONE, PanelPage.State.DIFFERENT, PanelPage.State.UNCONFIRMED -> true
            else -> false
        }
        var entry: String? = null
        var checking = false
    }

    private val attempts = LinkedHashMap<String, Attempt>()
    private var grant: Grant? = null

    @Synchronized fun begin(state: String, host: String, base: String): String? {
        val screen = window()?.takeUnless { it.atSteps } ?: return null
        val site = here()?.takeIf { it.host == host && it.base == base } ?: return null
        attempts.values.removeAll { it.expires <= clock() }
        if (attempts.size >= 16) attempts.remove(attempts.keys.first())
        val slot = (0..15).first { n -> attempts.values.none { it.slot == n } }
        val a = Attempt(site, screen, slot, clock() + 600_000)
        attempts[state] = a
        return "${a.cookie}=${a.proof}; Path=/callback; HttpOnly; SameSite=Lax; Max-Age=600"
    }

    /** Called inside the sign-in save lock, only after the credentials have been stored. */
    @Synchronized fun won(req: Request, auth: StoredAuth): Response? {
        revoke()
        val a = attempts.remove(req.query["state"]) ?: return null
        if (!req.proves(a.cookie, a.proof) || a.expires <= clock() || req.headers["host"] != a.site.host ||
            a.site != here() || a.screen !== window() || auth.haBase != a.site.base) return null
        val epoch = generation()
        if (!saved(auth) || epoch != generation()) return null
        if (!waiting()) return null
        attempts.clear()
        val g = Grant(a, epoch, clock())
        grant = g
        // A same-site navigation from a clean document carries Strict cookies after the cross-site OAuth return.
        return PanelPage.start("$COOKIE=${g.cookie}; Path=$PATH; HttpOnly; SameSite=Strict; Max-Age=$COOKIE_SECONDS")
    }

    private fun Request.proves(name: String, secret: String): Boolean {
        val value = headers["cookie"]?.split(';')?.map { it.trim() }?.singleOrNull { it.startsWith("$name=") } ?: return false
        return MessageDigest.isEqual(value.substringAfter('=').toByteArray(), secret.toByteArray())
    }

    private fun current(g: Grant, now: Long = clock()) = grant === g && now < g.expires && generation() == g.epoch && here() == g.attempt.site
    private fun pending(g: Grant) = window() === g.attempt.screen && g.attempt.screen.atSteps && waiting()

    @Synchronized fun handle(req: Request): Response {
        val g = grant ?: return PanelPage.closed()
        val a = g.attempt
        if (req.headers["host"] != a.site.host || !req.proves(COOKIE, g.cookie) || req.query.isNotEmpty()) return PanelPage.closed()
        val now = clock()
        if (!current(g, now)) { revoke(); return PanelPage.closed() }
        if (req.method == "POST") {
            if (req.headers["origin"] != "http://${a.site.host}" ||
                req.headers["content-type"]?.substringBefore(';') != "application/x-www-form-urlencoded") return PanelPage.closed()
            val form = String(req.body, Charsets.US_ASCII)
            val add = "nonce=${g.nonce}&action=add"
            if (form == add && g.accepted) return PanelPage.redirect()
            if (g.state != PanelPage.State.OFFER || !pending(g)) return PanelPage.closed()
            when (form) {
                "nonce=${g.nonce}&action=later" -> g.state = PanelPage.State.LATER
                add -> {
                    g.expires = now + ADD_MS
                    g.state = PanelPage.State.WORKING
                    a.screen.show(Notice.Working)
                    launch { work(g, g.offer) }
                }
                else -> return PanelPage.closed()
            }
            return PanelPage.redirect()
        }
        if (req.method != "GET") return PanelPage.closed()
        if ((g.state == PanelPage.State.CHECKING || g.state == PanelPage.State.OFFER) && !waiting()) {
            g.state = PanelPage.State.SIGNED_IN
        }
        if (g.state == PanelPage.State.CHECKING && !g.checking) {
            // The sign-in notification and the greeting can still be on the way to the main thread.
            if (window() !== a.screen || now - g.start > 15_000) g.state = PanelPage.State.MANUAL
            else if (a.screen.atSteps) {
                g.checking = true
                launch { work(g, null) }
            }
        }
        if (g.state == PanelPage.State.OFFER && !pending(g)) g.state = PanelPage.State.MANUAL
        return PanelPage.draw(g.state, a.site.base, a.site.panel.name, g.offer?.home.orEmpty(), g.nonce, g.entry)
    }

    private fun work(g: Grant, offer: PanelFlow.Offer?) {
        val site = g.attempt.site
        val flow = runCatching {
            client(site, g.epoch, { synchronized(this) { current(g) } }, { pending(g) })
        }.getOrNull()
        val invite = if (offer == null) flow?.offer(site.panel) else null
        val result = if (offer != null) flow?.add(site.panel, offer) else null
        synchronized(this) {
            if (grant !== g) return
            if (!current(g)) { revoke(); return }
            if (g.state == PanelPage.State.SIGNED_IN) return
            g.offer = invite ?: offer
            g.state = when {
                result is PanelFlow.Result.Added -> PanelPage.State.DONE
                result is PanelFlow.Result.Different -> { g.entry = result.entry; PanelPage.State.DIFFERENT }
                offer != null -> PanelPage.State.UNCONFIRMED
                !waiting() -> PanelPage.State.SIGNED_IN
                invite != null && pending(g) -> PanelPage.State.OFFER
                else -> PanelPage.State.MANUAL
            }
            if (offer != null) {
                // Back closes the offer, but the screen that accepted it may still need the entry's name.
                g.attempt.screen.show(g.entry?.let { Notice.Different(it) })
            }
        }
    }

    private fun revoke() {
        val screen = grant?.attempt?.screen
        grant = null
        if (screen != null && screen === window() && screen.notice is Notice.Working) screen.show(null)
    }

    @Synchronized fun stop() { attempts.clear(); revoke() }

    companion object {
        const val PATH = "/signin/panel"
        private const val COOKIE = "gw_add"
        private const val OFFER_MS = 180_000L
        // From the tap, budget 8 s for the token, 16 s to open the socket, twelve 8 s replies
        // (two for auth, five to check, five to read back), three 12 s HTTP calls and 3 s of retries.
        // That's 159 s. Cleanup replaces readback. Leave time to read the result on the phone.
        private const val ADD_MS = 240_000L
        private const val COOKIE_SECONDS = (OFFER_MS + ADD_MS) / 1_000
    }
}
