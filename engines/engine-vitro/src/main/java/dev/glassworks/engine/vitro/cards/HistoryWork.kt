/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Handler
import android.util.Log

/**
 * Makes a history's lines on [GraphWork]'s thread: every value is read and most are sampled away again, which takes a second
 * of the S1's time for four sensors' week. One set at a time, and of those asked for meanwhile only the last: a sensor that
 * reports faster than its lines are made still gets each set drawn, never a queue of old ones. Main thread.
 */
internal class HistoryWork(private val main: Handler) {
    private var running = false
    private var next: (() -> Unit)? = null

    /** What's asked for after [drop] counts; what was on its way isn't drawn. */
    private var generation = 0

    fun <T> run(make: () -> T, done: (T) -> Unit) {
        if (running) {
            next = { run(make, done) }
            return
        }
        running = true
        val gen = generation
        GraphWork.run(main, { runCatching(make) }) { made ->
            running = false
            made.onFailure { Log.w("VitroGraph", "history lines failed", it) }
            try {
                if (gen == generation) made.onSuccess(done)
            } finally {
                next.also { next = null }?.invoke()
            }
        }
    }

    /** Nothing asked for until now is drawn: the card shows something else, or went. */
    fun drop() {
        generation++
        next = null
    }
}
