/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.Handler
import android.util.Log

/**
 * Makes a history's lines. Every value is read and most are sampled away again, which takes a second of the S1's time for
 * four sensors' week, so all but a light history's ([light]) are made off the main thread. One set at a time, and of those
 * asked for meanwhile only the last: a sensor that reports faster than its lines are made still gets sets drawn, never a
 * queue of old ones. Main thread.
 */
internal class HistoryWork(private val main: Handler) {
    private var running = false
    private var next: (() -> Unit)? = null

    /** What's asked for after [drop] counts; what was on its way isn't drawn. */
    private var generation = 0

    /** Whether lines that were asked for haven't come yet. */
    var waiting = false
        private set

    /**
     * [make]s, then [done], on the main thread at once if it's [light]. Otherwise it's made off it, unless something newer is
     * asked for before it can start.
     */
    fun <T> run(light: Boolean, make: () -> T, done: (T) -> Unit) {
        if (light) {
            // Newer than any on its way.
            drop()
            return done(make())
        }
        waiting = true
        if (running) {
            next = { run(false, make, done) }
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

    companion object {
        /** Values whose lines the main thread makes between two frames, and as many as it makes for a chart that's still empty. */
        private const val LIGHT = 250
        private const val FIRST = 1_000

        /** Whether [values] are few enough for the main thread. A chart's [first] drawing takes nothing off the screen meanwhile. */
        fun light(values: Int, first: Boolean): Boolean = values <= if (first) FIRST else LIGHT

        fun values(history: HistoryResult?): Int = history?.line.orEmpty().sumOf { u -> u.data.sumOf { it.states.size + it.statistics.orEmpty().size } }
    }
}
