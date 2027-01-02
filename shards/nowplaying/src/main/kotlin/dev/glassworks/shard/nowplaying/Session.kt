/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.nowplaying

import dev.glassworks.shard.MediaPlayback
import dev.glassworks.shard.MediaPlayerState

/**
 * When the screen shows and for which player. It decides from what the players do and what people did, and touches nothing:
 * the shard feeds it and does what it says. Times are elapsedRealtime's.
 *
 * A player's music runs from when it starts to when it has stopped for [STOPPED_MS], which players do between two tracks
 * too, or has been paused for [PAUSED_MS]. A person who closes the screen closes it for that music: the next one shows.
 */
internal class Session(private val order: List<String>) {
    private class Music(val since: Long) {
        /** When it stopped or paused; null while it plays. */
        var quietSince: Long? = null
        var paused = false
        var dismissed = false
        /** Someone asked to see it, whatever the settings say. */
        var asked = false

        fun over(now: Long) = quietSince?.let { now - it >= limit } ?: false
        val limit get() = if (paused) PAUSED_MS else STOPPED_MS
    }

    private val states = HashMap<String, MediaPlayerState>()
    private val music = HashMap<String, Music>()

    /** The player on screen now, or null. */
    var shown: String? = null
        private set

    fun state(entityId: String): MediaPlayerState? = states[entityId]

    /** [entityId] is in [state] at [now]. */
    fun heard(entityId: String, state: MediaPlayerState, now: Long) {
        if (entityId !in order) return
        states[entityId] = state
        val running = music[entityId]?.takeUnless { it.over(now) }
        if (plays(state)) {
            if (running == null) music[entityId] = Music(now) else running.quietSince = null
        } else if (running != null) {
            val paused = state.playback == MediaPlayback.PAUSED
            if (running.quietSince == null || running.paused != paused) running.quietSince = now
            running.paused = paused
        }
    }

    /** A person closed the screen. */
    fun dismiss() {
        shown?.let { music[it] }?.apply { dismissed = true; asked = false }
        shown = null
    }

    /** Someone asked for the screen: whatever still has music shows. */
    fun ask() {
        music.values.forEach { it.dismissed = false; it.asked = true }
    }

    /** The player to show at [now], if any: the one that's up while its music lasts, or else what started last. */
    fun decide(auto: Boolean, now: Long): String? {
        music.entries.removeAll { it.value.over(now) }
        fun wanted(id: String) = music[id]?.let { !it.dismissed && (auto || it.asked || id == shown) } == true
        fun playing(id: String) = music[id]?.quietSince == null
        val candidates = order.filter(::wanted)
        // One that paused makes way for one that plays.
        val current = shown?.takeIf { it in candidates && (playing(it) || candidates.none(::playing)) }
        // One that stopped has a moment left, but it only keeps a screen: with no song to name, it never gets one.
        fun named(id: String) = !states[id]?.title.isNullOrBlank()
        shown = current ?: candidates.filter(::playing).ifEmpty { candidates.filter(::named) }.maxByOrNull { music.getValue(it).since }
        return shown
    }

    /** When to [decide] again if nothing happens meanwhile; null when only news can change it. */
    fun nextAt(): Long? = music.values.mapNotNull { m -> m.quietSince?.let { it + m.limit } }.minOrNull()

    companion object {
        const val STOPPED_MS = 5_000L
        const val PAUSED_MS = 60_000L

        /** Home Assistant's content types that are something to watch: the screen is for music. */
        private val WATCHED = setOf("tvshow", "episode", "season", "movie", "video", "game", "image", "app")

        /** Music plays. An announcement has no title, so it doesn't bring up the screen. */
        fun plays(state: MediaPlayerState) =
            (state.playback == MediaPlayback.PLAYING || state.playback == MediaPlayback.BUFFERING) &&
                !state.title.isNullOrBlank() && state.contentType !in WATCHED
    }
}
