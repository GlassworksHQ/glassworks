/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

internal class CameraTalk(
    private val muted: () -> Boolean,
    private val pause: ((Boolean) -> Unit) -> Unit,
    private val resume: () -> Unit,
) {
    @Volatile private var owner: Any? = null
    @Volatile private var waiting: ((Boolean) -> Unit)? = null
    val held: Boolean get() = owner != null

    /** Acquire, reply and release run on the main thread. A late reply belongs only to its own request. */
    fun acquire(ready: (Boolean) -> Unit): () -> Unit {
        if (held || muted()) {
            ready(false)
            return {}
        }
        val token = Any()
        owner = token
        fun release() {
            if (owner !== token) return
            waiting = null
            owner = null
            if (!muted()) resume()
        }
        val answer: (Boolean) -> Unit = answer@{ released ->
            if (owner !== token || waiting == null) return@answer
            waiting = null
            val granted = released && !muted()
            if (!granted) release()
            ready(granted)
        }
        waiting = answer
        pause(answer)
        return ::release
    }

    /** A stopped voice executor can discard a pending release callback. */
    fun cancelPending(post: (() -> Unit) -> Unit) {
        val answer = waiting ?: return
        post { answer(false) }
    }
}
