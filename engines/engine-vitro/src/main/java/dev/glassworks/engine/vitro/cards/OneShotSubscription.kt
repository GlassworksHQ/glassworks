/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Handler
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * A subscription read once, for its first answer ([TodoListCardView]'s list read through `todo/item/subscribe`):
 * [end] ends it for whoever comes first, its first event or error (on the socket's thread, maybe before `subscribeWs`
 * has returned the handle), the card's detach or failure, or a newer read. The session renews every subscription on
 * each reconnect, so one never ended would stay on Home Assistant for the session. A handle [attach]ed after the end
 * is released at once.
 */
internal class OneShotSubscription {
    private val ended = AtomicBoolean(false)
    private val handle = AtomicReference<(() -> Unit)?>(null)

    /** Ends it; true for the one call that did. The handle is released on [main], outside the socket's callback. */
    fun end(main: Handler): Boolean {
        if (!ended.compareAndSet(false, true)) return false
        handle.getAndSet(RELEASED)?.takeIf { it !== RELEASED }?.let { release(it, main) }
        return true
    }

    /** The handle `subscribeWs` returned: kept until [end], or released now if that came first. */
    fun attach(unsub: () -> Unit, main: Handler) {
        if (!handle.compareAndSet(null, unsub)) release(unsub, main)
    }

    private fun release(unsub: () -> Unit, main: Handler) {
        main.post { runCatching { unsub() } }
    }

    private companion object {
        val RELEASED: () -> Unit = {}
    }
}
