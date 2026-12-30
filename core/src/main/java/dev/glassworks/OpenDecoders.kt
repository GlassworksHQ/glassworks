/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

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

    /** [asked]: main thread. */
    private class Entry(val kind: String, val holder: Holder, var asked: Boolean = false)

    private val entries = LinkedHashSet<Entry>()
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** What [releaseThen] runs once the decoders are free. Set and run on the main thread. */
    @Volatile private var then: (() -> Unit)? = null

    /** The process is about to end: [releaseThen] waits for the decoders. A second restart has nothing to do. */
    val leaving: Boolean get() = then != null

    /** Any decoder that isn't known to be free, or given up on. Any thread. */
    val any: Boolean get() = synchronized(entries) { entries.isNotEmpty() }

    /**
     * [holder] opens a decoder now. Close what it returns once the decoder is free, not when it's asked to go: until then
     * the process would end under it. Once [holder] has answered, a decoder it opens again needs an entry of its own.
     * [kind] is a word for the log: the sort of player, never an address or an entity. [holder] is asked on the main
     * thread. Any thread.
     */
    fun opened(kind: String, holder: Holder): AutoCloseable {
        val entry = Entry(kind, holder)
        synchronized(entries) { entries += entry }
        // One that opens while the process waits to end goes right away again, within the same limit.
        if (leaving) main.post(::askAll)
        return AutoCloseable { free(entry) }
    }

    /**
     * Frees every decoder, also one that opens meanwhile, then runs [then] on the main thread, once: when all are free,
     * after [LIMIT_MS] at the latest, and at once when none is open. [then] ends the process, so a call while an earlier
     * one waits does nothing. Main thread.
     */
    fun releaseThen(then: () -> Unit) {
        if (leaving) return
        // Before the first look at the list: one that opens on another thread from here on sees it, and goes too.
        this.then = then
        // First, so nothing a player does below can lose it.
        main.postDelayed(overdue, LIMIT_MS)
        askAll()
        end()
    }

    private val overdue = Runnable {
        // Given up on: an end that comes in two steps (the one of setup) doesn't wait for them again.
        end(giveUp = true)
    }

    private fun askAll() {
        if (!leaving) return
        for (entry in synchronized(entries) { entries.filter { !it.asked } }) {
            entry.asked = true
            // A player's own trouble, whatever it is, never costs the restart.
            runCatching { entry.holder.release { free(entry) } }.onFailure { e ->
                Log.w(TAG, "Couldn't release a decoder (${entry.kind}): ${e.javaClass.simpleName}")
                free(entry)
            }
        }
    }

    private fun free(entry: Entry) {
        if (synchronized(entries) { entries.remove(entry) } && leaving) main.post { end() }
    }

    /** Runs what [releaseThen] was asked to, unless a decoder is still open: that look and the decision are one step. */
    private fun end(giveUp: Boolean = false) {
        val left: List<String>
        val run = synchronized(entries) {
            if (entries.isNotEmpty() && !giveUp) return
            left = entries.map { it.kind }
            entries.clear()
            then.also { then = null }
        } ?: return
        main.removeCallbacks(overdue)
        if (left.isNotEmpty()) Log.w(TAG, "Still not free after $LIMIT_MS ms, ending anyway: ${left.joinToString()}")
        run()
    }

    /** Tests: nothing is open and nothing waits. The process, and so this, outlives each of them. */
    fun forgetForTests() {
        synchronized(entries) { entries.clear() }
        then = null
        main.removeCallbacks(overdue)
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

/**
 * Releases this player; [freed] runs once its decoders are free, on any thread. Media3's own `release()` waits 500 ms at
 * the most and then returns as if all were well, so its return doesn't say so. [freed] is queued ahead of it: the playback
 * thread gets there first, and ends only after the release. On the player's own thread.
 */
fun ExoPlayer.releaseThen(freed: () -> Unit) {
    // A player that can't even be stopped has nobody left to answer.
    runCatching { freeDecoders(freed) }.onFailure { freed() }
    release()
}
