/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId
import dev.glassworks.voice.ReplyEnd
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/** Where [ReplySpeaker]'s work runs, one thing at a time. A test's has its own time. */
internal interface ReplyWork {
    /** ms on one clock that only goes forward. */
    val now: Long

    fun post(block: () -> Unit)

    /** Runs [block] in [ms]; the result takes it back. */
    fun after(ms: Long, block: () -> Unit): () -> Unit

    /** Runs what blocks, beside the rest. */
    fun aside(block: () -> Unit)

    fun close()
}

/** [ReplyWork] on a thread that starts with the first work. After [close] nothing runs. */
internal class ReplyThread : ReplyWork {
    private val threads = lazy {
        Executors.newScheduledThreadPool(1) { r -> Thread(r, "assist-speaker").apply { isDaemon = true } }
    }
    private val exec: ScheduledExecutorService by threads
    @Volatile private var closed = false

    override val now: Long get() = android.os.SystemClock.elapsedRealtime()
    override fun post(block: () -> Unit) { after(0, block) }

    override fun after(ms: Long, block: () -> Unit): () -> Unit {
        if (closed) return {}
        val task = try {
            exec.schedule({ try { block() } catch (e: Exception) { VoiceLog.w("A reply's step failed", e) } }, ms, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) {
            return {}
        }
        return { task.cancel(false) }
    }

    override fun aside(block: () -> Unit) {
        Thread(block, "assist-reply-load").apply { isDaemon = true; start() }
    }

    override fun close() {
        closed = true
        if (threads.isInitialized()) exec.shutdown()
    }
}

/**
 * Plays the assistant's replies on a media player of Home Assistant's, the one in **Play replies on**, or on the panel
 * (docs/design/voice/replies-on-a-speaker.md). It stands between the voice controller and the panel's own player: announcements
 * always go to the panel, and so does a reply whenever the speaker can't take it.
 *
 * Everything goes over the panel's ESPHome connection. With no speaker picked it asks Home Assistant nothing and passes every call
 * straight on. A reply's address is never logged: who has it can hear the reply.
 *
 * @param panel the panel's own player
 * @param ownMac this panel's MAC in Home Assistant, so it never picks itself
 * @param load downloads and measures a reply; may block
 * @param changed [status] or [speakers] is another one now; any thread
 */
internal class ReplySpeaker(
    private val link: HomeAssistantLink,
    private val panel: dev.glassworks.device.UrlPlayer,
    private val prefs: VoicePrefs,
    private val ownMac: String,
    private val load: (String) -> LoadedReply?,
    private val changed: () -> Unit,
    private val work: ReplyWork = ReplyThread(),
) : dev.glassworks.voice.UrlPlayer, HomeAssistantLink.Listener {

    /** Where replies go now, and if not to the speaker, why. */
    enum class Status {
        /** No speaker is picked. */
        PANEL,
        NOT_CONNECTED,

        /** Home Assistant was asked and hasn't answered yet. */
        ASKING,

        /** Home Assistant doesn't let this panel run actions, or didn't answer. */
        NOT_ALLOWED,
        NOT_FOUND,
        UNTESTED,
        OWN,

        /** Home Assistant can't reach the speaker now. */
        UNAVAILABLE,

        /** It didn't play the last [MAX_FAILURES] replies. It gets the next one after its state changes. */
        FAILING,
        READY,
    }

    @Volatile var status = Status.PANEL
        private set

    /** The speakers to offer, by name: tested ones, without this panel's own. */
    @Volatile var speakers: List<Speaker> = emptyList()
        private set

    /** A speaker has the reply now, or is about to get it. */
    @Volatile var speaking = false
        private set

    /** Whether the next reply goes to the speaker. */
    @Volatile private var away = false

    /** Whether calls take their turn on [work], as they do from the pick of a speaker on. */
    @Volatile private var inTurn = false

    /** Voice is on. */
    @Volatile private var running = false

    // From here on only [work] reads and writes.
    private var connected = false
    private var entity = ""
    private var state: String? = null
    private var features = 0L

    /** The players as Home Assistant last listed them; null before its answer. */
    private var known: List<Speaker>? = null
    private var unanswered: (() -> Unit)? = null
    private val waiting = ArrayList<(Status) -> Unit>()
    private var failures = 0
    private var reply: Reply? = null

    /** Until then the speaker may still start a reply that it was asked for and that didn't end as it should. */
    private var lateUntil = Long.MIN_VALUE

    /** Nothing played before that reply, so `playing` and a stop after it are the reply's, if no newer one is on its way. */
    private var lateShows = false

    init { link.listener = this }

    // ---------------------------------------------------------------- the speaker

    /** Voice is on: follows the picked speaker. */
    fun start() {
        running = true
        if (prefs.replySpeaker.isNotEmpty()) picked()
    }

    /** Voice is off. */
    fun stopFollowing() {
        running = false
        if (inTurn) work.post { reply?.stop(); follow() }
    }

    /** Another speaker was picked, or none ([VoicePrefs.replySpeaker]). */
    fun picked() {
        inTurn = true
        work.post { follow() }
    }

    /** The device stops for good. */
    fun close() {
        link.listener = null
        work.close()
    }

    private fun follow() {
        val next = if (running) prefs.replySpeaker else ""
        if (next != entity) {
            entity = next
            state = null
            features = 0
            failures = 0
            val ids = if (next.isEmpty()) emptyList() else ATTRIBUTES.map { HomeAssistantStateId(next, it) }
            link.follow(ids.toSet())
            // Home Assistant says nothing new about one that a shard follows already.
            if (ids.isNotEmpty() && connected) link.request(ids)
        }
        if (entity.isNotEmpty() && connected && known == null) ask()
        update()
    }

    /** Looks for speakers, for the settings page: [done] hears how it went. The first time, Home Assistant may have to be told to allow it. */
    fun find(done: (Status) -> Unit) = work.post {
        if (!connected) return@post done(Status.NOT_CONNECTED)
        waiting += done
        ask()
        update()
    }

    private fun ask(again: Boolean = true) {
        if (unanswered != null) return
        val sent = link.call(TestedSpeakers.question) { r ->
            work.post {
                if (!r.success) VoiceLog.w("Home Assistant couldn't list its speakers")
                answered(if (r.success) TestedSpeakers.parse(r.response, ownMac) else emptyList())
            }
        }
        unanswered = when {
            // It drops the call without a word when it may not run actions.
            sent -> work.after(ANSWER_MS) { answered(null) }
            // A connection takes states and actions one after the other.
            connected && again -> work.after(AGAIN_MS) { unanswered = null; ask(again = false) }
            else -> return answered(null)
        }
    }

    private fun answered(list: List<Speaker>?) {
        unanswered?.invoke()
        unanswered = null
        known = list
        update()
        val result = if (list == null) (if (connected) Status.NOT_ALLOWED else Status.NOT_CONNECTED) else Status.READY
        waiting.toList().also { waiting.clear() }.forEach { it(result) }
    }

    override fun state(state: HomeAssistantState) = work.post { heard(state.id, state.value) }

    override fun available(available: Boolean) = work.post {
        connected = available
        state = null
        known = null
        unanswered?.invoke()
        unanswered = null
        if (available) {
            if (entity.isNotEmpty()) {
                link.request(ATTRIBUTES.map { HomeAssistantStateId(entity, it) })
                ask()
            }
        } else {
            reply?.lost()
            waiting.toList().also { waiting.clear() }.forEach { it(Status.NOT_CONNECTED) }
        }
        update()
    }

    private fun heard(id: HomeAssistantStateId, value: String) {
        if (id.entityId != entity) return
        when (id.attribute) {
            null -> {
                if (state != null && value != state) failures = 0
                if (lateShows && reply == null && state == SpeakerReply.PLAYING && value in SpeakerReply.AT_REST) lateUntil = minOf(lateUntil, work.now + SpeakerReply.QUIET_MS)
                state = value
                reply?.state(value)
            }
            FEATURES -> features = value.toLongOrNull() ?: 0
            CONTENT -> reply?.content(value.takeUnless { it == HomeAssistantState.GONE }.orEmpty())
        }
        update()
    }

    private fun update() {
        val list = known
        val speaker = list?.firstOrNull { it.entityId == entity }
        val now = when {
            entity.isEmpty() -> Status.PANEL
            !connected -> Status.NOT_CONNECTED
            list == null -> if (unanswered != null) Status.ASKING else Status.NOT_ALLOWED
            state == null -> Status.NOT_FOUND
            speaker?.own == true -> Status.OWN
            speaker?.can == null -> Status.UNTESTED
            state == UNAVAILABLE -> Status.UNAVAILABLE
            failures >= MAX_FAILURES -> Status.FAILING
            else -> Status.READY
        }
        away = now == Status.READY && takesIt()
        val offered = list.orEmpty().filter { it.can != null && !it.own }.sortedBy { it.name.lowercase() }
        // A list that is asked for again keeps what the page shows.
        val same = now == status && (list == null || offered.map { it.entityId to it.name } == speakers.map { it.entityId to it.name })
        if (list != null) speakers = offered
        status = now
        if (!same) changed()
    }

    /** A reply would replace the music of a player that can't announce, and the music doesn't come back. */
    private fun takesIt() = !busy() || features and ANNOUNCES != 0L

    private fun busy() = state == SpeakerReply.PLAYING || state == SpeakerReply.BUFFERING

    // ---------------------------------------------------------------- the replies

    override val streamsReplies: Boolean get() = !away

    override fun play(urls: List<String>, onDone: (Boolean) -> Unit) {
        if (!inTurn) return panel.play(urls, onDone)
        work.post { reply?.stop(); panel.play(urls, onDone) }
    }

    override fun playReply(url: String, onDone: (ReplyEnd) -> Unit) {
        if (!inTurn) return super.playReply(url, onDone)
        work.post {
            reply?.stop()
            if (!away) return@post here(url, onDone)
            val next = Reply(url, onDone)
            reply = next
            speaking = true
            // Its length says when it is over, and the panel says it from the file if it has to.
            work.aside { load(url).let { work.post { next.loaded(it) } } }
        }
    }

    override fun stop() {
        if (!inTurn) return panel.stop()
        work.post { reply?.stop(); panel.stop() }
    }

    private fun here(url: String, onDone: (ReplyEnd) -> Unit) = panel.play(listOf(url)) { ok -> work.post { onDone(said(ok)) } }

    /** How a reply the panel said ended. Its own silence isn't enough while the speaker may still say an earlier one. */
    private fun said(ok: Boolean) = if (!ok) ReplyEnd.FAILED else if (work.now < lateUntil) ReplyEnd.UNSURE else ReplyEnd.QUIET

    /** One reply that was meant for the speaker, until it is over. */
    private inner class Reply(private val url: String, private val onDone: (ReplyEnd) -> Unit) {
        private var file: LoadedReply? = null
        private var course: SpeakerReply? = null
        private var quietBefore = false

        /** The speaker was asked, and it isn't known to be done. */
        private var open = false
        private var timer: (() -> Unit)? = null
        private var over = false

        fun loaded(r: LoadedReply?) {
            if (over) { r?.file?.delete(); return }
            file = r
            // Asked again, as things can have changed while it loaded. The speaker wasn't asked: a normal reply on the panel.
            if (r == null || !away) return onPanel()
            quietBefore = !busy()
            val name = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
            val c = SpeakerReply(r.millis, work.now, quietBefore, prefs.speakerAnswersFirst) { it.contains(name) }
            course = c
            val sent = link.call(HomeAssistantAction("media_player.play_media", mapOf(
                "entity_id" to entity, "media_content_id" to url, "media_content_type" to "music", "announce" to "true",
            ))) { answer ->
                work.post {
                    if (over || course !== c) return@post
                    if (!answer.success) VoiceLog.w("Home Assistant couldn't play the reply on the speaker") // its message can have the address
                    c.answered(answer.success, work.now)
                    if (c.answeredFirst) prefs.speakerAnswersFirst = true
                    look()
                }
            }
            if (!sent) { course = null; return onPanel() }
            open = true
            look()
        }

        fun state(value: String) { course?.let { it.state(value, work.now); look() } }
        fun content(value: String) { course?.let { it.content(value); look() } }
        fun lost() { course?.let { it.lost(); look() } }

        /** Ends it if its time has come, else looks again then. */
        private fun look() {
            timer?.invoke()
            timer = null
            val (at, end) = course?.outlook() ?: return
            val left = at - work.now
            if (left > 0) { timer = work.after(left) { look() }; return }
            course = null
            when (end) {
                SpeakerReply.End.QUIET -> {
                    failures = 0
                    open = false
                    val listens = known?.firstOrNull { it.entityId == entity }?.can == SpeakerCan.PLAY_AND_LISTEN && work.now >= lateUntil
                    finish(if (listens) ReplyEnd.QUIET else ReplyEnd.UNSURE)
                }
                SpeakerReply.End.OVER -> { failures = 0; finish(ReplyEnd.UNSURE) }
                SpeakerReply.End.SPEAK_HERE -> {
                    failures++
                    VoiceLog.i("The speaker didn't play the reply ($failures in a row); the panel does")
                    silence()
                    onPanel()
                    update()
                }
            }
        }

        /** The panel says it. If the speaker was asked, it may still start, so the panel doesn't listen after. */
        private fun onPanel() {
            speaking = false
            late()
            panel.play(listOf(file?.let { "file://${it.file.path}" } ?: url)) { ok ->
                work.post { finish(if (ok && open) ReplyEnd.UNSURE else said(ok)) }
            }
        }

        private fun late() {
            if (!open) return
            lateUntil = work.now + LATE_MS
            lateShows = quietBefore
        }

        /** Somebody stopped it, or something else plays. Nobody speaks after that. */
        fun stop() {
            if (over) return
            if (course != null) silence() else if (!speaking) panel.stop()
            finish(ReplyEnd.FAILED)
        }

        /** Not with music before: this would stop somebody's music. */
        private fun silence() {
            if (quietBefore) link.call(HomeAssistantAction("media_player.media_stop", mapOf("entity_id" to entity))) {}
        }

        private fun finish(end: ReplyEnd) {
            if (over) return
            over = true
            late()
            course = null
            timer?.invoke()
            file?.file?.delete()
            if (reply === this) { reply = null; speaking = false }
            onDone(end)
        }
    }

    companion object {
        /** How long Home Assistant may take to answer [TestedSpeakers.question]. */
        const val ANSWER_MS = 5_000L
        private const val AGAIN_MS = 1_000L
        const val MAX_FAILURES = 3

        /** How long a reply may still turn up on the speaker after it should have ended. A guess: Home Assistant doesn't tell. */
        const val LATE_MS = 60_000L

        private const val UNAVAILABLE = "unavailable"
        private const val FEATURES = "supported_features"
        private const val CONTENT = "media_content_id"

        /** `MediaPlayerEntityFeature.MEDIA_ANNOUNCE`. */
        private const val ANNOUNCES = 1L shl 20

        /** The state last, so the rest is known when it comes. */
        private val ATTRIBUTES = listOf(FEATURES, CONTENT, null)
    }
}
