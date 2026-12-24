/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.shards

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId
import dev.glassworks.shard.MediaCommand
import dev.glassworks.shard.MediaCommandResult
import dev.glassworks.shard.MediaPlayer
import dev.glassworks.shard.MediaPlayerState
import dev.glassworks.shard.MediaPlayers
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Home Assistant's media players for the panel's shards ([MediaPlayers]), over the panel's ESPHome connection: their state
 * and attributes come as ESPHome's `homeassistant` sensors get them, and play, pause, skip and seek go as its
 * `homeassistant.action` does. The panel's sign-in isn't used, and a picture's address never reaches a shard.
 *
 * Home Assistant sends each attribute on its own, and before 2026.12 it says nothing when one goes away: a radio station
 * after a song would keep the song's artist. So after a change this asks for every attribute once more, with the state
 * last. The answers come in the order asked, so an attribute without one by the time the state's arrives is gone. News may
 * come in between and looks the same: then it asks again.
 *
 * Everything but [Handle.send] and [Handle.copyArtwork] runs on the main thread. Nothing runs while no shard follows one.
 */
class HaMediaPlayers(
    private val link: HomeAssistantLink,
    /** Fetches a picture from Home Assistant, by the path or address the entity gave ([HaArtwork]), while it's still wanted. */
    private val fetch: (picture: String, out: OutputStream, wanted: () -> Boolean) -> Boolean,
    private val main: Handler = Handler(Looper.getMainLooper()),
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    private val wall: () -> Long = System::currentTimeMillis,
) : HomeAssistantLink.Listener {
    private val players = LinkedHashMap<String, Tracked>()
    private val clocks = ClockSkew()
    private val lost = Runnable { players.values.forEach { it.forget() } }

    init { link.listener = this }

    override fun state(state: HomeAssistantState) {
        val at = elapsed()
        main.post { players[state.id.entityId]?.heard(state.id.attribute, state.value, at) }
    }

    override fun available(available: Boolean) {
        main.post {
            main.removeCallbacks(lost)
            // A changed entity list makes Home Assistant reconnect: that isn't the music stopping.
            if (available) {
                players.values.forEach { it.again() }
            } else {
                players.values.forEach { it.pause() }
                main.postDelayed(lost, LOST_MS)
            }
        }
    }

    private fun follow() = link.follow(players.values.flatMapTo(LinkedHashSet()) { it.ids })

    /** One player, whichever shards follow it. */
    internal inner class Tracked(val entityId: String) {
        /** The state last: its answer ends a check. */
        val ids = (ATTRIBUTES + null).map { HomeAssistantStateId(entityId, it) }
        val handles = ArrayList<Handle>()
        private val values = HashMap<String?, String>()
        @Volatile var state = HaMediaState.UNKNOWN
            private set
        /** The picture's name for the shards and where it is. */
        @Volatile var picture: Pair<String, String>? = null
            private set
        private var pictures = 0

        /** The attributes answered since the check that runs now asked; null while none runs. */
        private var answered: HashSet<String?>? = null
        /** Something came twice during that check: news among the answers. */
        private var mixed = false
        /** Whether what comes now is news, and not what was so before the panel asked. */
        private var live = false
        private var positionTime = 0L

        private val check = Runnable {
            answered = if (link.request(ids)) HashSet() else null
            mixed = false
            if (answered != null) main.postDelayed(unanswered, ANSWER_MS)
        }
        /** Home Assistant has no such entity: it doesn't even send a state. */
        private val unanswered = Runnable { forget() }
        private val publish = Runnable { publishNow() }

        fun heard(attribute: String?, value: String, at: Long) {
            if (answered?.add(attribute) == false) mixed = true
            val new = value.takeUnless { it.isEmpty() || it == HomeAssistantState.GONE }
            val old = if (new == null) values.remove(attribute) else values.put(attribute, new)
            if (new != old) {
                if (attribute == HaMediaState.POSITION || attribute == HaMediaState.POSITION_AT) moved(at)
                // A new track, or a new state: what the last one had and this one doesn't went without a word.
                if (attribute in TELLING && answered == null) soon(check, CHECK_MS)
                soon(publish, PUBLISH_MS)
            }
            if (attribute == null) checked(news = old != null && new != old)
        }

        private fun moved(at: Long) {
            val time = HaMediaState.time(values[HaMediaState.POSITION_AT])
            positionTime = if (time == null) at else at - clocks.age(time, live, at, wall() - (elapsed() - at))
        }

        /** The state came, which ends a check. [news]: it's another than before, so it may not be the answer. */
        private fun checked(news: Boolean) {
            val got = answered ?: return
            answered = null
            main.removeCallbacks(unanswered)
            // The answers may still be on their way: nothing is gone until a check says so undisturbed.
            if (news || mixed) soon(check, CHECK_MS)
            if (news) return
            if (values.keys.retainAll { it == null || it in got }) soon(publish, PUBLISH_MS)
            live = true
        }

        /** Asks for everything: Home Assistant is back, or a shard follows it now. */
        fun again() {
            pause()
            check.run()
        }

        /** Nobody answers now: a check that runs says nothing about the player. What's known stays, until [again] or [forget]. */
        fun pause() {
            live = false
            answered = null
            main.removeCallbacks(check)
            main.removeCallbacks(unanswered)
        }

        fun forget() {
            answered = null
            live = false
            values.clear()
            publishNow()
        }

        /** What a track change sends comes one attribute at a time: the shards hear of it once. */
        private fun publishNow() {
            main.removeCallbacks(publish)
            val at = values[HaMediaState.PICTURE_LOCAL] ?: values[HaMediaState.PICTURE]
            if (at != picture?.second) picture = at?.let { "${++pictures}" to it }
            val now = HaMediaState.of(values, picture?.first, positionTime)
            if (HaMediaState.same(now, state)) return
            state = now
            handles.toList().forEach { it.changed(now) }
        }

        private fun soon(what: Runnable, ms: Long) {
            main.removeCallbacks(what)
            main.postDelayed(what, ms)
        }

        fun end() {
            listOf(check, unanswered, publish).forEach(main::removeCallbacks)
        }
    }

    /** The players for one shard's run: [stop] lets go of them all. */
    inner class Host(internal val guard: (() -> Unit) -> Unit) : MediaPlayers {
        private val open = ArrayList<Handle>()
        private val pictures = PerMinute(MAX_PICTURES, elapsed)
        @Volatile private var stopped = false

        override fun follow(entityId: String, onChange: (MediaPlayerState) -> Unit): MediaPlayer {
            if (Looper.myLooper() != main.looper) throw IllegalStateException("MediaPlayers.follow is for the main thread")
            if (stopped) throw IllegalStateException("the shard stopped")
            if (!ENTITY.matches(entityId)) throw IllegalArgumentException("not a media player: '$entityId'")
            if (open.size >= MAX_FOLLOWED) throw IllegalArgumentException("a shard follows $MAX_FOLLOWED media players at most")
            val known = players[entityId]
            val tracked = known ?: Tracked(entityId).also { players[entityId] = it }
            val handle = Handle(this, tracked) { if (!stopped) guard { onChange(it) } }
            tracked.handles += handle
            open += handle
            if (known == null) {
                follow()
                // Home Assistant may follow it on this connection already, for a shard that let go: then it says nothing new.
                tracked.again()
            } else if (tracked.state !== HaMediaState.UNKNOWN) {
                main.post { if (!handle.closed) handle.changed(tracked.state) }
            }
            return handle
        }

        fun stop() {
            stopped = true
            val close = Runnable { open.toList().forEach { it.close() } }
            if (Looper.myLooper() == main.looper) close.run() else main.post(close)
        }

        internal fun closed(handle: Handle) { open -= handle }
        internal fun mayFetch() = !stopped && pictures.admit()
        internal val running get() = !stopped
    }

    internal inner class Handle(
        private val host: Host,
        private val tracked: Tracked,
        val changed: (MediaPlayerState) -> Unit,
    ) : MediaPlayer {
        @Volatile var closed = false
            private set
        override val entityId get() = tracked.entityId
        override val state get() = tracked.state

        override fun send(command: MediaCommand, done: (MediaCommandResult) -> Unit) = act(
            when (command) {
                MediaCommand.PLAY -> "media_play"
                MediaCommand.PAUSE -> "media_pause"
                MediaCommand.NEXT -> "media_next_track"
                MediaCommand.PREVIOUS -> "media_previous_track"
            }, emptyMap(), done,
        )

        override fun seek(positionMs: Long, done: (MediaCommandResult) -> Unit) =
            act("media_seek", mapOf("seek_position" to (positionMs.coerceAtLeast(0) / 1000.0).toString()), done)

        private fun act(action: String, data: Map<String, String>, done: (MediaCommandResult) -> Unit) {
            val once = AtomicBoolean()
            fun finish(result: MediaCommandResult) {
                if (once.compareAndSet(false, true)) main.post { if (host.running) host.guard { done(result) } }
            }
            val sent = !closed && host.running &&
                link.call(HomeAssistantAction("media_player.$action", mapOf("entity_id" to entityId) + data)) {
                    finish(if (it.success) MediaCommandResult.DONE else MediaCommandResult.FAILED)
                }
            if (sent) main.postDelayed({ finish(MediaCommandResult.NO_ANSWER) }, ACTION_MS) else finish(MediaCommandResult.NOT_CONNECTED)
        }

        override fun copyArtwork(artwork: String, destination: OutputStream): Boolean {
            if (Looper.myLooper() == main.looper) throw IllegalStateException("MediaPlayer.copyArtwork asks Home Assistant: not on the main thread")
            fun wanted() = !closed && host.running && tracked.picture?.first == artwork
            val (_, at) = tracked.picture?.takeIf { it.first == artwork } ?: return false
            return wanted() && host.mayFetch() && fetch(at, destination, ::wanted)
        }

        override fun close() {
            if (Looper.myLooper() != main.looper) throw IllegalStateException("MediaPlayer.close is for the main thread")
            if (closed) return
            closed = true
            host.closed(this)
            tracked.handles -= this
            if (tracked.handles.isNotEmpty()) return
            tracked.end()
            players -= entityId
            this@HaMediaPlayers.follow()
        }
    }

    companion object {
        const val MAX_FOLLOWED = 8
        const val MAX_PICTURES = 20

        /** After a change, how long to let the rest of it arrive before asking for all of it. */
        const val CHECK_MS = 300L
        /** How long the values of one change are gathered before the shards hear of it. */
        const val PUBLISH_MS = 80L
        /** Home Assistant answers a check at once, or has no such entity. */
        const val ANSWER_MS = 5_000L
        /** How long Home Assistant may be away before its players count as unavailable. */
        const val LOST_MS = 20_000L
        /** How long an action may take. Home Assistant waits for the player itself, and some are slow. */
        const val ACTION_MS = 8_000L

        private val ENTITY = Regex("media_player\\.[a-z0-9_]+")
        private val TELLING = setOf(null, HaMediaState.TITLE, HaMediaState.ARTIST, HaMediaState.ALBUM, HaMediaState.TYPE,
            HaMediaState.PICTURE, HaMediaState.PICTURE_LOCAL, HaMediaState.DURATION)
        private val ATTRIBUTES: List<String?> = listOf(HaMediaState.NAME, HaMediaState.FEATURES, HaMediaState.TITLE, HaMediaState.ARTIST,
            HaMediaState.ALBUM, HaMediaState.TYPE, HaMediaState.DURATION, HaMediaState.POSITION, HaMediaState.POSITION_AT,
            HaMediaState.PICTURE, HaMediaState.PICTURE_LOCAL)
    }
}

/**
 * How old a time of Home Assistant's is, although its clock and the panel's differ. A time just reported can't be from the
 * future, and the freshest one so far was new when it came, so it says how far the clocks are apart. That's kept against the
 * time since the panel started, which goes on evenly when the panel's clock is set, as after a start without a network.
 */
internal class ClockSkew {
    /** Home Assistant's clock is at most this far behind the time since the panel started. */
    private var apart: Long? = null

    /**
     * The true age of [time], which came when the panel had run for [elapsed] ms and its clock said [wall]. [live]: it was
     * just reported, not found when the panel asked.
     */
    fun age(time: Long, live: Boolean, elapsed: Long, wall: Long): Long {
        val since = elapsed - time
        if (live || wall < time) apart = minOf(apart ?: since, since)
        // Until Home Assistant reported one, the panel's clock is all there is to go by.
        return (since - (apart ?: (elapsed - wall))).coerceAtLeast(0)
    }
}

/** At most [limit] in any minute. */
internal class PerMinute(private val limit: Int, private val now: () -> Long) {
    private val recent = ArrayDeque<Long>()

    @Synchronized fun admit(): Boolean {
        val time = now()
        while (recent.isNotEmpty() && time - recent.first() >= 60_000) recent.removeFirst()
        if (recent.size >= limit) return false
        recent.addLast(time)
        return true
    }
}
