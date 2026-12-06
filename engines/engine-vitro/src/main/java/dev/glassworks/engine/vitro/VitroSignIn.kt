/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.os.Handler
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
        tokens(false) { t -> if (t !is HaToken.SignedOut) main.post { schedule(retry) } }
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
    }
}
