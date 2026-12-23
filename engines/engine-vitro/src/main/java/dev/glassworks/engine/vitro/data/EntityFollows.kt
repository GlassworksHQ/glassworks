/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.data

import android.os.Handler

/**
 * The entities the page's dialogs follow while they're open ([HaDashboardClient.followWhile]), across the clients of one
 * page. Main thread.
 *
 * - A follow ends [LINGER_MS] after its dialog says so: a dialog that closes keeps its states until it's off the screen,
 *   and one opened from another takes over what they share before the first lets go.
 * - A new client ([source]) follows for the dialogs still open: a restart leaves them on the screen.
 */
internal class EntityFollows(private val main: Handler) {
    private inner class Follow(val ids: Set<String>) {
        var end: (() -> Unit)? = null
        var ending = false
        val finish = Runnable { finish(this) }
    }

    private val follows = LinkedHashSet<Follow>()

    /** The current client's [HaDashboardClient.followWhile]. */
    var source: ((Set<String>) -> () -> Unit)? = null
        set(value) {
            settle()
            field = value
            for (f in follows) {
                f.end?.invoke()
                f.end = value?.invoke(f.ids)
            }
        }

    fun follow(ids: Set<String>): () -> Unit {
        val f = Follow(ids)
        f.end = source?.invoke(ids)
        follows += f
        return {
            if (!f.ending) {
                f.ending = true
                main.postDelayed(f.finish, LINGER_MS)
            }
        }
    }

    private fun finish(f: Follow) {
        main.removeCallbacks(f.finish)
        if (follows.remove(f)) f.end?.invoke()
    }

    /** The client is about to go: what was still lingering ends on it now. */
    fun settle() = follows.filter { it.ending }.forEach(::finish)

    companion object {
        /** Longer than a dialog takes to leave the screen (300 ms at most). */
        const val LINGER_MS = 500L
    }
}
