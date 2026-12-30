/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.os.Looper
import dev.glassworks.engine.vitro.model.CardConfig

/**
 * Call on the main thread before the first draw, including when the first entity arrives. Keep the
 * returned function with this request and call it after applying its result (also empty or error).
 * A replacement inherits the original deadline. Later refreshes leave the usable card alone.
 */
internal fun CardSurface.beginInitialRead(config: CardConfig): () -> Unit {
    if (loadingClosed || failure != null) return {}
    val slot = loadingSlot ?: surfaceContext.session.loadingSlots?.forRead(this, config) ?: return {}
    return slot.beginRead()
}

internal class InitialRead(private val session: VitroSession, private val finish: (force: Boolean) -> Unit) {
    private var latest: Any? = null
    val pending get() = latest != null
    val limit = Runnable { finish(true) }
    private val unsubscribe = session.watchConnection { connected -> if (!connected) session.main.post(limit) }

    init {
        // One backstop per card even if several requests replace one another.
        session.main.postDelayed(limit, 10_000L)
        if (!session.haConnected()) session.main.post(limit)
    }

    fun begin(): () -> Unit {
        val token = Any()
        latest = token
        fun done() {
            if (latest !== token) return
            latest = null
            finish(false)
        }
        return { if (Looper.myLooper() == session.main.looper) done() else session.main.post { done() } }
    }

    fun close() {
        latest = null
        unsubscribe()
        session.main.removeCallbacks(limit)
    }
}
