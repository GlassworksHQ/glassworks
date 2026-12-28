/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the music pane plays now, for the dashboard ([MusicOverlay]): which source, the track, its cover and
 * where it is. Each field the source didn't send is null.
 *
 * @property playing The source sends audio now. A paused or stopped one keeps its track for a few seconds.
 * @property positionMs Where the track was at [atMs] (`System.nanoTime` in ms), moving at [speed]; -1 when unknown.
 * @property durationMs The track's length, or 0 when unknown or endless.
 * @property commands What the panel can tell the source to do now ([MusicHub.command]); empty when it can't.
 */
data class MusicNow(
    val source: Source? = null,
    val playing: Boolean = false,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val cover: Cover? = null,
    val positionMs: Long = -1,
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val atMs: Long = 0,
    val commands: Set<Command> = emptySet(),
) {
    /** What the controls ask a source to do. */
    enum class Command { PLAY, PAUSE, PREVIOUS, NEXT }

    /** Where the music comes from; [label] is what the pill shows when the track has no name. */
    enum class Source(val label: String) { SENDSPIN("Music Assistant"), AIRPLAY("AirPlay") }

    /** Which track this is: a new one peeks, and Close hides the controls until it changes. Null while nothing has the speaker. */
    val key: String? get() = source?.let { "$it|$title|$artist|$album" }

    /** The position at [t] (`System.nanoTime` in ms), within the track; -1 when unknown. */
    fun positionAt(t: Long): Long {
        if (positionMs < 0) return -1
        val p = positionMs + ((t - atMs) * speed).toLong()
        return if (durationMs > 0) p.coerceIn(0, durationMs) else p.coerceAtLeast(0)
    }
}

/** The track's cover: Music Assistant gives a link to it, AirPlay sends the image. [id] changes when the cover does. */
sealed class Cover {
    abstract val id: String

    data class Link(val url: String) : Cover() {
        override val id get() = url
    }

    /** AirPlay's image; [count] tells one image from the next. */
    class Image(val count: Int, val bytes: ByteArray) : Cover() {
        override val id get() = "airplay:$count"
        override fun equals(other: Any?) = other is Image && other.count == count
        override fun hashCode() = count
    }
}

/**
 * The running pane supplies [now] and signals [changed] for source updates and scheduled track changes.
 * The overlay calculates the current position from [MusicNow.positionAt]. Listeners run on the calling thread.
 */
class MusicHub {
    @Volatile private var source: (() -> MusicNow)? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** Asks [MusicNow.Source] to carry out a command from [MusicNow.commands]. Main thread; returns at once. */
    @Volatile var command: (MusicNow.Source, MusicNow.Command) -> Unit = { _, _ -> }

    /**
     * [MusicNow.Source]'s own volume, when the card's slider shows and moves that instead of the panel's: Music
     * Assistant's volume for this player, so the two always match (maintainer, 2026-12-05). Null for none.
     */
    @Volatile var volume: (MusicNow.Source) -> SourceVolume? = { null }

    /** A source's own volume, 0 to 100. Main thread; [set] and [mute] return at once. */
    interface SourceVolume {
        val level: Int
        val muted: Boolean
        fun set(level: Int)
        fun mute(on: Boolean)
    }

    fun attach(s: () -> MusicNow) { source = s; changed() }

    /** The pane stopped: nothing plays. Only if [s] is still the one attached. */
    fun detach(s: () -> MusicNow) {
        if (source === s) { source = null; changed() }
    }

    /** What plays now; nothing while the pane is off. Never blocks on the network. */
    fun now(): MusicNow = source?.let { s -> runCatching { s() }.getOrNull() } ?: MusicNow()

    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }

    /** Something the overlay shows may have changed: the sources, the track, the setting. */
    fun changed() { for (l in listeners) runCatching { l() } }
}
