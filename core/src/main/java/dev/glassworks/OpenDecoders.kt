/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The media decoders this process has open, so it can let go of them before it ends itself.
 *
 * Android's codec service holds a decoder for the app. When the process just ends, the service has to clean up after it,
 * and the lululemon Studio Mirror 1.1's doesn't: the dead app's decoder crashes the whole service as soon as the next
 * one is made, which is the restarted app's first camera (logs of 2026-12-30). Released first, a decoder does no harm.
 *
 * It can't help where something else ends the process: a force-stop, an update being installed, low memory, a crash.
 */
object OpenDecoders {
    /** Frees a decoder. [release] never waits, and `done` may be called on any thread, also more than once. */
    fun interface Holder {
        fun release(done: () -> Unit)
    }

    /** How long the end of the process waits for the decoders. */
    const val LIMIT_MS = 500L

    private const val TAG = "Glassworks"

    private class Entry(val kind: String, val holder: Holder)

    private val entries = LinkedHashSet<Entry>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** The kinds [releaseThen] still waits for, or null while it doesn't. Main thread. */
    private var waiting: MutableList<String>? = null

    /** The process is about to end: [releaseThen] waits for the decoders. A second restart has nothing to do. Main thread. */
    val leaving: Boolean get() = waiting != null

    /** Any decoder that isn't known to be free. Any thread. */
    val any: Boolean get() = synchronized(entries) { entries.isNotEmpty() }

    /**
     * [holder] opens a decoder now. Close what it returns once the decoder is free, not when it's asked to go: until then
     * the process would end under it. [kind] is a word for the log: the sort of player, never an address or an entity.
     * [holder] is asked on the main thread. Any thread.
     */
    fun opened(kind: String, holder: Holder): AutoCloseable {
        val entry = Entry(kind, holder)
        synchronized(entries) { entries += entry }
        return AutoCloseable { synchronized(entries) { entries -= entry } }
    }

    /**
     * Frees every decoder, then runs [then] on the main thread, once: when all are free, after [LIMIT_MS] at the latest,
     * and at once when none is open. [then] ends the process, so a call while an earlier one waits does nothing. Main
     * thread.
     */
    fun releaseThen(then: () -> Unit) {
        if (waiting != null) return
        val open = synchronized(entries) { entries.toList() }
        if (open.isEmpty()) return then()
        val left = open.mapTo(ArrayList()) { it.kind }
        waiting = left
        fun finish() {
            if (waiting !== left) return
            waiting = null
            then()
        }
        // First, so nothing a player does below can lose it.
        main.postDelayed({
            if (waiting === left) Log.w(TAG, "Still not free after $LIMIT_MS ms, ending anyway: ${left.joinToString()}")
            finish()
        }, LIMIT_MS)
        for (entry in open) {
            val answered = AtomicBoolean()
            val done = {
                if (answered.compareAndSet(false, true)) main.post { left -= entry.kind; if (left.isEmpty()) finish() }
            }
            try {
                entry.holder.release(done)
            } catch (e: Throwable) { // a player's own trouble, whatever it is, never costs the restart
                Log.w(TAG, "Couldn't release a decoder (${entry.kind}): ${e.javaClass.simpleName}")
                done()
            }
        }
    }
}

/**
 * Frees this player's decoders without waiting for them, for [OpenDecoders]: stopping resets the renderers, which
 * releases their codecs, on the playback thread, and [done] is queued there behind it. On the player's own thread.
 */
@androidx.annotation.OptIn(UnstableApi::class)
fun ExoPlayer.freeDecoders(done: () -> Unit) {
    stop()
    if (!Handler(playbackLooper).post(done)) done()
}
