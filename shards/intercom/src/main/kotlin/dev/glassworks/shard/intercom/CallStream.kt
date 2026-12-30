/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.intercom

/**
 * Android's call stream at full while a call's audio is open (#940). Android keeps its own volume for
 * STREAM_VOICE_CALL (1 of 5 on an S1 Plus), which the panel's volume never moves. At full, the call's level is the
 * panel's alone ([CallVolume]).
 *
 * What the stream was goes into [store] before it moves, so it always comes back: [restore] when a call's audio
 * closes and when the shard stops, and again at the next start if the app died mid-call. A raise while a mark is
 * there keeps the mark: the level a crash left is never taken for the person's own.
 */
class CallStream(
    private val stream: Stream,
    private val store: Store,
    /** Which stream, in the log: the ring's goes up and back the same way ([RingSettings]). */
    private val name: String = "call",
    private val log: (String) -> Unit = {},
) {
    /** The stream's volume, in Android's steps. */
    interface Stream {
        val max: Int
        var index: Int

        /** Whether it may move now. The ring's may not while Android is silenced: that would switch the silence off. */
        val movable: Boolean get() = true
    }

    /** Where the level to come back to is kept, on disk, written before the stream moves. */
    interface Store {
        /** The stream's level before the raise, or -1 with none waiting. */
        var raisedFrom: Int
    }

    fun raise() {
        val max = stream.max
        if (max <= 0 || !stream.movable) return
        if (store.raisedFrom < 0) store.raisedFrom = stream.index
        if (stream.index != max) stream.index = max
        log("$name stream at $max of $max (was ${store.raisedFrom})")
    }

    /** The person's own level: the one to come back to while it's raised, or a crash left it so. */
    val own: Int get() = store.raisedFrom.let { if (it < 0) stream.index else it }

    fun restore() {
        val was = store.raisedFrom
        // Silenced since the raise: the mark stays, for the next restore.
        if (was < 0 || !stream.movable) return
        stream.index = was
        store.raisedFrom = -1
        log("$name stream back at $was")
    }
}
