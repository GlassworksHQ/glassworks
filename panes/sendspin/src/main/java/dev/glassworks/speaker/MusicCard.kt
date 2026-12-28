/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.speaker

/**
 * When the music pane's Now playing card shows, and what it says (maintainer, 2026-12-05). It's opt-in ("Show what's
 * playing", off by default), so music playing through the whole house never covers a dashboard unless someone asks.
 *
 * - It shows while Sendspin or AirPlay plays, and for [lingerMs] after it stops or pauses, then goes. While its sheet
 *   is open it stays, so a paused track can be played again; the wait starts when the sheet closes.
 * - Close hides it until the next track or the next start.
 * - It hides while the video pane shows anything: that sound has the speaker, or the picture covers the dashboard.
 *
 * Times are `System.nanoTime` in ms. Main thread; not thread-safe.
 */
class MusicCard(private val lingerMs: Long = LINGER_MS) {
    /** What the card shows, or null while it's hidden. */
    var shown: MusicNow? = null
        private set

    /** Whether the card can change by itself without news: something plays, or the card lingers. */
    var live = false
        private set

    private var key: String? = null
    private var closedKey: String? = null
    private var wasPlaying = false
    private var stoppedAt = -1L
    private var lingerFrom = -1L
    private var wasHeld = false

    /**
     * Works out the card for [n] at [t]. [enabled]: the setting. [covered]: the video pane shows something. [held]: its
     * sheet is open, so a paused track stays (someone may press Play) and lingers from when the sheet closes.
     */
    fun update(n: MusicNow, t: Long, enabled: Boolean, covered: Boolean, held: Boolean = false): MusicNow? {
        val k = n.key
        if (k != key) { key = k; closedKey = null } // the next track
        if (n.playing) {
            if (!wasPlaying) closedKey = null // the next start
            stoppedAt = -1
        } else if (wasPlaying) {
            stoppedAt = t
        }
        // The wait starts when the music stops, or when the sheet closes: the first update after it closed.
        if (n.playing || wasPlaying || held || wasHeld) lingerFrom = t
        wasPlaying = n.playing
        wasHeld = held
        val lingering = !n.playing && stoppedAt >= 0 && (held || t - lingerFrom < lingerMs)
        live = enabled && k != null && (n.playing || lingering)
        shown = n.takeIf { live && !covered && closedKey != k }
        return shown
    }

    /** A held card starts its wait on release. Playing tracks need no polling. */
    fun remaining(t: Long): Long? = if (!live || wasHeld || wasPlaying) null else (lingerMs - (t - lingerFrom)).coerceAtLeast(1)

    /** Close: hidden until the next track or the next start. */
    fun close() {
        closedKey = key
        shown = null
    }

    /** The time the position stands at: while the card lingers, where it stopped. */
    fun positionTime(t: Long): Long = if (stoppedAt >= 0) minOf(stoppedAt, t) else t

    companion object {
        /** How long the card stays after the music stops or pauses. */
        const val LINGER_MS = 6_000L

        /** The first line: the track's title, or where it comes from. */
        fun title(n: MusicNow): String = n.title?.takeIf { it.isNotBlank() } ?: n.source?.label.orEmpty()

        /** The second line: the artist and the album; where it comes from when the track has a title and nothing else. */
        fun subtitle(n: MusicNow): String {
            val by = listOfNotNull(n.artist, n.album).filter { it.isNotBlank() }.joinToString(" · ")
            return by.ifEmpty { if (n.title.isNullOrBlank()) "" else n.source?.label.orEmpty() }
        }

        /** Where the track is, 0 to 1, at [t]; null when the source doesn't say how long it is. */
        fun progress(n: MusicNow, t: Long): Float? {
            if (n.durationMs <= 0) return null
            val p = n.positionAt(t)
            return if (p < 0) null else (p.toFloat() / n.durationMs).coerceIn(0f, 1f)
        }
    }
}
