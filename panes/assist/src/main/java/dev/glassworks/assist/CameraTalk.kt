/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.os.Handler
import android.os.Looper

internal class CameraTalk(
    private val muted: () -> Boolean,
    private val pause: ((Boolean) -> Unit) -> Unit,
    private val resume: () -> Unit,
) {
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var stopping = false
    @Volatile private var owner: Request? = null
    val held: Boolean get() = owner != null

    private inner class Request(var waiting: ((Boolean) -> Unit)?, val revoked: (() -> Unit)?) {
        var draining = false
        val timeout: Runnable = Runnable { answer(false) }

        fun answer(released: Boolean): Unit = synchronized(this@CameraTalk) {
            if (owner !== this) return@synchronized
            val ready = waiting ?: return@synchronized
            waiting = null
            main.removeCallbacks(timeout)
            val granted = released && !muted()
            if (!granted) release()
            ready(granted)
        }

        fun release(): Unit = synchronized(this@CameraTalk) {
            waiting = null
            if (owner !== this) return@synchronized
            main.removeCallbacks(timeout)
            owner = null
            if (!stopping && !muted()) resume()
        }
    }

    /** Voice model downloads share the recorder's executor. Time out independently on main. */
    @Synchronized fun acquire(revoked: (() -> Unit)? = null, ready: (Boolean) -> Unit): () -> Unit {
        if (stopping || held || muted()) {
            ready(false)
            return {}
        }
        val request = Request(ready, revoked)
        owner = request
        main.postDelayed(request.timeout, 2_500L)
        pause(request::answer)
        return request::release
    }

    /** Stop may run off main. Don't resume a stopping engine or let its late reply affect a new owner. */
    @Synchronized fun beginStop(post: (() -> Unit) -> Unit) {
        stopping = true
        val old = owner ?: return
        // The camera stops its recorder on another thread. A restart must stay muted until
        // the camera acknowledges teardown by releasing the grant.
        if (old.waiting == null && old.revoked != null) {
            if (!old.draining) {
                old.draining = true
                post { if (owner === old) old.revoked.invoke() }
            }
            return
        }
        owner = null
        main.removeCallbacks(old.timeout)
        if (old.waiting != null) post { old.waiting?.invoke(false) }
    }

    @Synchronized fun endStop() { stopping = false }
}
