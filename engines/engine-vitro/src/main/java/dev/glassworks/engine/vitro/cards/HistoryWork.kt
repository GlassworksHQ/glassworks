/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Handler
import android.util.Log

/**
 * Makes a history's lines off the main thread: every value is read and most are sampled away again, which takes a second of
 * the S1's time for four sensors' week. One set at a time, and of those asked for meanwhile only the last: a sensor that
 * reports faster than its lines are made still gets sets drawn, never a queue of old ones. Main thread.
 */
internal class HistoryWork(private val main: Handler) {
    private var running = false
    private var next: (() -> Unit)? = null

    /** What's asked for after [drop] counts; what was on its way isn't drawn. */
    private var generation = 0

    /** Whether lines that were asked for haven't come yet. */
    var waiting = false
        private set

    /** [make]s off the main thread, then [done] on it, unless something newer was asked for before it could start. */
    fun <T> run(make: () -> T, done: (T) -> Unit) {
        waiting = true
        if (running) {
            next = { run(make, done) }
            return
        }
        running = true
        val gen = generation
        GraphWork.run(main, { runCatching(make) }, GraphWork.lines) { made ->
            running = false
            made.onFailure { Log.w("VitroGraph", "history lines failed", it) }
            val after = next
            next = null
            if (gen == generation) waiting = after != null
            try {
                if (gen == generation) made.onSuccess(done)
            } finally {
                // Something [done] asked for itself is newer.
                if (after != null && next == null && !running) after()
            }
        }
    }

    /** Nothing asked for until now is drawn: the card shows something else, or went. */
    fun drop() {
        generation++
        next = null
        waiting = false
    }
}
