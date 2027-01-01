/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import dev.glassworks.device.HomeAssistantLink
import dev.glassworks.esphome.HomeAssistantAction
import dev.glassworks.esphome.HomeAssistantState
import dev.glassworks.esphome.HomeAssistantStateId
import dev.glassworks.voice.ReplyEnd
import dev.glassworks.voice.VoiceEvent
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Where [ReplySpeaker]'s work runs, one thing at a time. A test's has its own time. */
internal interface ReplyWork {
    /** ms on one clock that only goes forward. */
    val now: Long

    fun post(block: () -> Unit)

    /** Runs [block] in [ms]; the result takes it back. */
    fun after(ms: Long, block: () -> Unit): () -> Unit

    /** Runs what blocks, beside the rest. */
    fun aside(block: () -> Unit)

    /** Runs [last] after what is due already, and nothing after it. */
    fun close(last: () -> Unit)
}

/** [ReplyWork] on a thread that starts with the first work. */
internal class ReplyThread : ReplyWork {
    private val threads = lazy {
        Executors.newScheduledThreadPool(1) { r -> Thread(r, "assist-speaker").apply { isDaemon = true } }
    }
    private val exec: ScheduledExecutorService by threads
    @Volatile private var closed = false

    override val now: Long get() = android.os.SystemClock.elapsedRealtime()
    override fun post(block: () -> Unit) { after(0, block) }

    @Suppress("TooGenericExceptionCaught") // one step that fails must not end the thread the next ones run on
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

    override fun close(last: () -> Unit) {
        if (closed) return
        if (threads.isInitialized()) after(0) { try { last() } finally { exec.shutdownNow() } }
        closed = true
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
 * @param own what this panel is called in Home Assistant ([TestedSpeakers.parse]), so a reply never comes back to it
 * @param load a reply's download, which hasn't started yet
 * @param changed [status] or [speakers] is another one now; any thread
 * @param listen opens the microphone for the answer to a question that waits, by itself, and says whether it did
 *   ([dev.glassworks.voice.VoiceAssistantController.answerByItself])
 * @param byItself the run that listens now is [listen]'s, not a person's
 * @param calledOff the panel was about to do that, and now waits for a person
 * @param inFront whether the app is on the screen, so that listening shows
 */
internal class ReplySpeaker(
    private val link: HomeAssistantLink,
    private val panel: dev.glassworks.device.UrlPlayer,
    private val prefs: VoicePrefs,
    private val own: () -> Set<String>,
    private val load: (String) -> ReplyLoad,
    private val changed: () -> Unit,
    private val work: ReplyWork = ReplyThread(),
    private val listen: (canListen: () -> Boolean, ownWords: (String) -> Boolean) -> Boolean = { _, _ -> false },
    private val byItself: () -> Boolean = { false },
    private val calledOff: () -> Unit = {},
    private val inFront: () -> Boolean = { true },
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

        /** Home Assistant ran the action and it failed, so nobody knows whose player it is. */
        NOT_LISTED,
        NOT_FOUND,

        /** It is this panel, or a group this panel is in. */
        OWN,

        /** It takes no media at all. */
        CANNOT_PLAY,

        /** Home Assistant can't reach the speaker now. */
        UNAVAILABLE,

        /** It didn't play the last [MAX_FAILURES] replies. It gets the next one after its state changes. */
        FAILING,
        READY,
    }

    @Volatile var status = Status.PANEL
        private set

    /** The speakers to offer, each with its name, by name: every player that takes media, without this panel's own. */
    @Volatile var speakers: List<Pair<String, String>> = emptyList()
        private set

    /** After a question the panel may listen by itself: the picked speaker is of a tested kind. */
    @Volatile var listens = false
        private set

    /** What to do after a question is the person's to pick: the speaker is there, and it isn't of a tested kind. */
    @Volatile var asksAfter = false
        private set

    /** The picked speaker may show when it is done. Not a Sonos: it never does. */
    @Volatile var showsEnd = true
        private set

    /** The last reply on the speaker, or null. */
    @Volatile var last: LastReply? = null
        private set

    /** The microphone seems to have heard the end of a reply, so a longer wait may help. Until it is longer, or the choice or the speaker is another. */
    val heardItself: Boolean get() = heardWith != null

    /** The choice and the wait that were on when it did. */
    @Volatile private var heardWith: Pair<AfterQuestion, Float>? = null

    /** The speaker that [asksAfter] is about. */
    @Volatile private var asksFor = ""

    /** A speaker has the reply now, or is about to get it. */
    @Volatile var speaking = false
        private set

    /** Whether the next reply goes to the speaker. */
    @Volatile private var away = false

    /** Whether calls take their turn on [work], as they do from the pick of a speaker on. */
    @Volatile private var inTurn = false

    /** Voice is on. */
    @Volatile private var running = false

    @Volatile private var entity = ""

    // From here on only [work] reads and writes.
    private var connected = false
    private var state: String? = null // null until the first report, GONE if explicitly removed
    private var features = 0L

    /** The players the speaker stands for now, by the attribute that names them ([MEMBERS]). It can change after the list. */
    private val members = HashMap<String, List<String>>()

    /** The players as Home Assistant last listed them; null before its answer. */
    @Volatile private var known: List<Speaker>? = null

    /** The list that [speakers] was made from. */
    private var shown: List<Speaker>? = null

    /** Home Assistant answered, but not with a list. */
    private var refused = false
    private var unanswered: (() -> Unit)? = null
    private val waiting = ArrayList<(Status) -> Unit>()
    private var failures = 0
    private var reply: Reply? = null

    /** Until then the speaker may still start a reply that it was asked for and that didn't end as it should. */
    private var lateUntil = Long.MIN_VALUE

    /** The speaker that answered a reply before its end, until it answers a long one after it. */
    private var answeredEarly = ""

    /** Nothing played before that reply, so `playing` and a stop after it are the reply's, if no newer one is on its way. */
    private var lateShows = false

    /** The speaker took that reply and its time is over. What kept the microphone closed is only that nobody had picked a rule that fits. */
    private var lateIsOver = false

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
        work.close { reply?.stop() }
    }

    private fun follow() {
        val next = if (running) prefs.replySpeaker else ""
        if (next != entity) {
            // The speaker that has a reply now is the old one, and nothing the new one says is about it.
            reply?.leave()
            lateShows = false
            entity = next
            callOff()
            last = null
            forgetWhatWasHeard()
            state = null
            features = 0
            members.clear()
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
                val list = if (r.success) TestedSpeakers.parse(r.response, own()) else null
                if (list == null) VoiceLog.w("Home Assistant couldn't list its speakers")
                answered(list, refused = list == null)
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

    private fun answered(list: List<Speaker>?, refused: Boolean = false) {
        unanswered?.invoke()
        unanswered = null
        known = list
        this.refused = refused
        update()
        val result = when {
            list != null -> Status.READY
            !connected -> Status.NOT_CONNECTED
            refused -> Status.NOT_LISTED
            else -> Status.NOT_ALLOWED
        }
        waiting.toList().also { waiting.clear() }.forEach { it(result) }
    }

    override fun state(state: HomeAssistantState) {
        // The worker may be asking Android which app is in front. Don't let a busy speaker
        // wait behind the very microphone opening it should cancel.
        if (state.id.attribute == null && state.id.entityId == entity && state.value !in SpeakerReply.AT_REST) interrupted = true
        work.post { heard(state.id, state.value) }
    }

    override fun available(available: Boolean) = work.post {
        connected = available
        state = null
        features = 0
        members.clear()
        known = null
        refused = false
        unanswered?.invoke()
        unanswered = null
        if (available) {
            if (entity.isNotEmpty()) {
                link.request(ATTRIBUTES.map { HomeAssistantStateId(entity, it) })
                ask()
            }
        } else {
            reply?.lost()
            callOff()
            waiting.toList().also { waiting.clear() }.forEach { it(Status.NOT_CONNECTED) }
        }
        update()
    }

    private fun heard(id: HomeAssistantStateId, value: String) {
        if (id.entityId != entity) return
        when (id.attribute) {
            null -> {
                // One that Home Assistant got after the list: whose it is isn't known yet.
                val wasMissing = state == null || state == HomeAssistantState.GONE
                if (wasMissing && value != HomeAssistantState.GONE && known?.none { it.entityId == entity } == true) ask()
                if (!wasMissing && value != state) failures = 0
                if (lateShows && reply == null && state == SpeakerReply.PLAYING && value in SpeakerReply.AT_REST) lateUntil = minOf(lateUntil, work.now + SpeakerReply.QUIET_MS)
                state = value
                if (value !in SpeakerReply.AT_REST) callOff() // it plays, or nobody knows
                reply?.state(value)
            }
            FEATURES -> features = value.toLongOrNull() ?: 0
            CONTENT -> reply?.content(value.takeUnless { it == HomeAssistantState.GONE }.orEmpty())
            in MEMBERS -> {
                val now = PLAYER.findAll(value).map { it.value }.toList()
                members[id.attribute!!] = now
                // As above: a member that is new since the list could be this panel.
                if (now.any { m -> known?.none { it.entityId == m } == true }) ask()
            }
        }
        update()
    }

    private fun update() {
        val list = known
        val speaker = list?.firstOrNull { it.entityId == entity }
        val now = when {
            entity.isEmpty() -> Status.PANEL
            !connected -> Status.NOT_CONNECTED
            list == null -> if (unanswered != null) Status.ASKING else if (refused) Status.NOT_LISTED else Status.NOT_ALLOWED
            // The player can report its playback capability before its state. That suffices to send a reply.
            state == HomeAssistantState.GONE || state == null && features == 0L -> Status.NOT_FOUND
            speaker == null -> if (unanswered != null) Status.ASKING else Status.NOT_FOUND
            comesBack(speaker, list) -> Status.OWN
            state == UNAVAILABLE -> Status.UNAVAILABLE
            features and TestedSpeakers.PLAYS == 0L -> Status.CANNOT_PLAY
            failures >= MAX_FAILURES -> Status.FAILING
            else -> Status.READY
        }
        away = now == Status.READY && takesIt()
        // A list that is asked for again keeps what the page shows.
        val offered = if (list == null || list === shown) speakers else TestedSpeakers.named(list.filter { it.plays && !TestedSpeakers.comesBack(it, list) })
        if (list != null) shown = list
        // It was picked before the list was there, or the speaker is of another kind now. One that can't play now
        // keeps it: some say that only while they can't be reached (Bluesound, Home Assistant 2026.12.4).
        val fits = !mayListen() && (prefs.replyAfter != AfterQuestion.DONE || speaker?.from != TestedSpeakers.SONOS)
        if (speaker != null && !fits && entity == prefs.replySpeaker && prefs.replyAfter != AfterQuestion.TAP) prefs.replyAfter = AfterQuestion.TAP
        // Before the list is there, what was picked for the speaker says that there was something to pick.
        // Right after a pick its state isn't here yet, so the list has to say that it can play.
        val picked = prefs.replyAfter != AfterQuestion.TAP
        val plays = speaker != null && (speaker.plays || features and TestedSpeakers.PLAYS != 0L)
        val asks = entity.isNotEmpty() && if (speaker == null) picked else (plays || picked) && !mayListen() && now != Status.OWN && now != Status.CANNOT_PLAY
        val shows = speaker?.from != TestedSpeakers.SONOS
        val same = now == status && mayListen() == listens && offered == speakers && asks == asksAfter && shows == showsEnd
        speakers = offered
        listens = mayListen()
        asksAfter = asks
        asksFor = entity
        showsEnd = shows
        status = now
        if (!same) changed()
    }

    /** As [TestedSpeakers.comesBack], with the members the speaker says it has now. */
    private fun comesBack(speaker: Speaker, list: List<Speaker>): Boolean {
        if (members.isEmpty()) return TestedSpeakers.comesBack(speaker, list)
        val now = Speaker(speaker.entityId, speaker.name, speaker.area, speaker.can, speaker.plays, speaker.own, members.values.flatten())
        return TestedSpeakers.comesBack(now, list)
    }

    /** The speaker is of a kind whose end was tested. For any other, nothing it says opens the microphone. */
    private fun mayListen() = known?.firstOrNull { it.entityId == entity }?.can == SpeakerCan.PLAY_AND_LISTEN

    /** What happens after a question on the speaker: what the person picked, where there is something to pick. */
    val after: AfterQuestion get() = prefs.replyAfter.takeIf { !mayListen() && (it != AfterQuestion.DONE || showsEnd) } ?: AfterQuestion.TAP

    /** Whether [what] can be picked for the speaker that is picked now: it is known what that is, and it fits. */
    fun takes(what: AfterQuestion) =
        what == AfterQuestion.TAP || asksAfter && asksFor == prefs.replySpeaker && (what != AfterQuestion.DONE || showsEnd) &&
            (what == after || known?.any { it.entityId == asksFor } == true)

    /** What the speaker [entityId] is called, or its ID before Home Assistant has told. */
    fun name(entityId: String): String =
        speakers.firstOrNull { it.first == entityId }?.second ?: known?.firstOrNull { it.entityId == entityId }?.name ?: entityId

    /** A reply would replace the music of a player that can't announce, and the music doesn't come back. */
    private fun takesIt() = !SpeakerReply.busy(state) || features and ANNOUNCES != 0L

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
            Reply(url, entity, onDone).also { reply = it }.load()
        }
    }

    override fun stop() {
        if (!inTurn) return panel.stop()
        work.post { reply?.stop(); panel.stop() }
    }

    private fun here(url: String, onDone: (ReplyEnd) -> Unit) = panel.play(listOf(url)) { ok -> work.post { onDone(said(ok)) } }

    /** How a reply the panel said ended. Its own silence isn't enough while the speaker may still say an earlier one. */
    private fun said(ok: Boolean) = if (!ok) ReplyEnd.FAILED else if (work.now < lateUntil) ReplyEnd.UNSURE else ReplyEnd.QUIET

    /** One reply that was meant for the speaker [to], until it is over. Another pick ends it ([leave]), so [entity] is [to] while it was asked. */
    private inner class Reply(private val url: String, private val to: String, private val onDone: (ReplyEnd) -> Unit) {
        private val load = load(url)
        private var loading = true
        private var file: LoadedReply? = null
        private val length get() = file?.millis ?: 0
        private var course: SpeakerReply? = null
        private var followPlayback = false

        private var after = AfterQuestion.TAP
        private var sentAt = 0L

        /** The speaker was asked, and it isn't known to be done. */
        private var open = false
        private var timer: (() -> Unit)? = null
        private var over = false

        /** The speaker took it, nothing else was on, and it had its time. */
        private var hadItsTime = false

        /** Its length says when it is over, and the panel says it from the file if it has to. Whatever goes wrong, the panel says it. */
        @Suppress("TooGenericExceptionCaught") // no memory for the file or a thread counts too: a reply is never lost
        fun load() {
            speaking = true
            timer = work.after(LOAD_MS) { load.close(); loaded(null) }
            try {
                work.aside {
                    val r = try { load.get() } catch (t: Throwable) { failed(t); null }
                    work.post { loaded(r) }
                }
            } catch (t: Throwable) { // no memory for a thread
                failed(t)
                loaded(null)
            }
        }

        /** Without its message, which can have the address. */
        private fun failed(t: Throwable) = VoiceLog.w("Could not load the reply (${t.javaClass.simpleName})")

        private fun loaded(r: LoadedReply?) {
            if (over || !loading) return
            loading = false
            timer?.invoke()
            timer = null
            file = r
            // Asked again, as things can have changed while it loaded. The speaker wasn't asked: a normal reply on the panel.
            if (r == null || !away || entity != to) return onPanel()
            val name = url.substringBefore('?').trimEnd('/').substringAfterLast('/')
            after = this@ReplySpeaker.after
            sentAt = work.now
            val c = SpeakerReply(r.millis, sentAt, state, prefs.answersFirst == to, after, answeredEarly == to) { it.contains(name) }
            followPlayback = c.followPlayback
            course = c
            val sent = link.call(say()) { answer ->
                work.post {
                    val open = !over && course === c
                    if (answer.success) learn(work.now - sentAt, open)
                    if (!open) return@post
                    if (!answer.success) VoiceLog.w("Home Assistant couldn't play the reply on the speaker") // its message can have the address
                    c.answered(answer.success, work.now)
                    look()
                }
            }
            if (!sent) { course = null; return onPanel() }
            open = true
            look()
        }

        /**
         * When the speaker answers, from an answer that took [ms]. One in the middle of a reply may only mean that somebody stopped it, so
         * just an answer at once says that it always comes first. A later one takes that back, even if the panel said the reply
         * itself by then. [ours]: the reply was still on, so the panel didn't stop it itself.
         */
        private fun learn(ms: Long, ours: Boolean) {
            val early = ms < length
            if (early && ours) answeredEarly = to
            if (ms <= AT_ONCE_MS) {
                if (early && ours) prefs.answersFirst = to
            } else if (prefs.answersFirst == to) {
                prefs.answersFirst = ""
                answeredEarly = to
            }
            if (!early && length >= TELLS_MS && answeredEarly == to) answeredEarly = ""
        }

        private fun say() =
            if (known?.firstOrNull { it.entityId == to }?.from == TestedSpeakers.MUSIC_ASSISTANT) {
                // The same announcement, without the chime it plays before one: the reply's length would be wrong, and a chime in a conversation odd.
                HomeAssistantAction("music_assistant.play_announcement", mapOf("entity_id" to to, "url" to url, "use_pre_announce" to "false"))
            } else {
                HomeAssistantAction("media_player.play_media", mapOf("entity_id" to to, "media_content_id" to url, "media_content_type" to "music", "announce" to "true"))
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
                    last = LastReply(length)
                    // An untested kind may say so too early, so for it this is only over: the next reply doesn't open the microphone either.
                    open = !mayListen()
                    hadItsTime = true
                    finish(if (!open && work.now >= lateUntil) ReplyEnd.QUIET else ReplyEnd.UNSURE)
                }
                SpeakerReply.End.CHOSEN -> {
                    failures = 0
                    open = false // by the person's own rule
                    last = LastReply(length)
                    // The microphone stays closed for the controller. A question then waits, and [asked] starts the extra wait.
                    due.set(if (work.now >= lateUntil) Due(sentAt, length, after) else null)
                    finish(ReplyEnd.UNSURE)
                    due.set(null)
                }
                SpeakerReply.End.OVER -> {
                    failures = 0
                    hadItsTime = followPlayback && connected
                    last = LastReply(length, noEnd = after == AfterQuestion.DONE && hadItsTime)
                    finish(ReplyEnd.UNSURE)
                }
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
            lateShows = followPlayback && mayListen()
            lateIsOver = hadItsTime
        }

        /** Another speaker was picked. If the old one was asked, it is stopped and that's the end; if not, the panel says it once it's loaded. */
        fun leave() { if (course != null) stop() }

        /** Somebody stopped it, or something else plays. Nobody speaks after that. */
        fun stop() {
            if (over) return
            if (course != null) silence() else if (!speaking) panel.stop()
            finish(ReplyEnd.FAILED)
        }

        /** Not with music before: this would stop somebody's music. */
        private fun silence() {
            if (followPlayback) link.call(HomeAssistantAction("media_player.media_stop", mapOf("entity_id" to to))) {}
        }

        private fun finish(end: ReplyEnd) {
            if (over) return
            over = true
            late()
            course = null
            timer?.invoke()
            load.close()
            if (reply === this) { reply = null; speaking = false }
            onDone(end)
        }
    }

    // ---------------------------------------------------------------- listening by itself after a question

    /** A reply that is over by the person's rule, until its question is there or it had none. */
    private class Due(val sentAt: Long, val length: Long, val rule: AfterQuestion)
    private val due = AtomicReference<Due?>()

    /** Takes back the extra wait that runs now. */
    @Volatile private var wait: (() -> Unit)? = null
    @Volatile private var interrupted = false

    /** How often the panel listened by itself since a person last did something. */
    @Volatile private var rounds = 0

    /** The next question needs a person: the last answer sounded like the reply itself. */
    @Volatile private var doubt = false

    /** What the assistant said last, to know its words again. Never logged or shown on the page. */
    @Volatile private var said = ""

    /** The microphone is, or was just now, open because [listen] did it. */
    @Volatile private var alone = false

    /** When a timer rang that nobody has turned off yet, as far as known. */
    @Volatile private var rang = NEVER

    /**
     * The question of the reply that just ended is on the screen. True if the panel listens by itself after the extra wait,
     * unless something comes in between: a tap, the wake word, a mute, a stop, a timer, or anything the speaker does.
     */
    fun asked(): Boolean {
        val d = due.getAndSet(null) ?: return false
        if (rounds >= MAX_ROUNDS || doubt || ringing() || after != d.rule) return false
        interrupted = false
        wait = work.after((prefs.replyWait * 1000).toLong()) { waited(d) }
        return true
    }

    @Suppress("TooGenericExceptionCaught") // whatever goes wrong, the panel's music has to go on
    private fun waited(d: Due) {
        wait = null
        val open = try {
            // Android is asked first, as that takes longest. Check again under the controller lock alongside mute.
            after == d.rule && inFront() && canListen() && listen(::canListen, ::heardOwn)
        } catch (t: Throwable) {
            VoiceLog.w("Could not listen for the answer (${t.javaClass.simpleName})")
            false
        }
        if (!open) return calledOff()
        rounds++
        last = LastReply(d.length, listenedMs = work.now - d.sentAt)
    }

    private fun canListen() = state in SpeakerReply.AT_REST && !ringing() && !interrupted

    /** The panel doesn't listen by itself after all. The question goes on waiting for a person. */
    private fun callOff() {
        wait?.invoke() ?: return
        wait = null
        calledOff()
    }

    /** What the assistant does ([VoiceEvent]). Any thread. */
    fun event(e: VoiceEvent) {
        when (e) {
            is VoiceEvent.Reply -> said = if (e.announcement) "" else e.text
            is VoiceEvent.Heard -> if (alone) heardOwn(e.text)
            is VoiceEvent.Question -> alone = false
            is VoiceEvent.WakeDetected -> { rang = NEVER; person() }
            // It comes twice for one run: when it is asked for, and once Home Assistant takes the sound.
            is VoiceEvent.Listening -> if (byItself()) alone = true else person()
            else -> { if (e !is VoiceEvent.Thinking && e !is VoiceEvent.Speaking) alone = false; if (wait != null) work.post { drop() } }
        }
    }

    /** A person answers or asks, so the panel may go on by itself for a while. */
    private fun person() {
        alone = false
        rounds = 0
        doubt = false
        if (wait != null) work.post { drop() }
    }

    private fun drop() {
        wait?.invoke()
        wait = null
    }

    /** True if [text] is how the reply ended. Then the next question needs a person, whatever happens with this one. */
    private fun heardOwn(text: String): Boolean {
        if (!OwnWords.endOf(said, text)) return false
        doubt = true
        heardWith = prefs.replyAfter to prefs.replyWait
        return true
    }

    /** A timer finished: it rings, and nobody should have to talk over it. */
    fun timerRang() {
        rang = work.now
        work.post { callOff() }
    }

    private fun ringing() = work.now < rang + RINGS_MS

    private fun forgetWhatWasHeard() {
        heardWith = null
        doubt = false
    }

    /** Another choice, or another wait. It counts from the next question on, so a wait that runs now ends. */
    fun ruleChanged() {
        heardWith?.let { (rule, wait) -> if (prefs.replyAfter != rule || prefs.replyWait > wait) forgetWhatWasHeard() }
        work.post {
            callOff()
            // Who picks a rule tries it right away.
            if (after != AfterQuestion.TAP && lateIsOver) lateUntil = Long.MIN_VALUE
            update()
        }
    }

    companion object {
        /** How often the panel listens by itself before it needs a tap or the wake word again. */
        const val MAX_ROUNDS = 3

        /** How long a finished timer stays on the screen if nobody turns it off ([dev.glassworks.TimerBoard]). */
        const val RINGS_MS = 60_000L
        private const val NEVER = Long.MIN_VALUE / 2

        /** How long Home Assistant may take to answer [TestedSpeakers.question]. */
        const val ANSWER_MS = 5_000L
        private const val AGAIN_MS = 1_000L
        const val MAX_FAILURES = 3

        /** How long a reply may still turn up on the speaker after it should have ended. A guess: Home Assistant doesn't tell. */
        const val LATE_MS = 60_000L

        /** An answer this soon is one that the speaker always gives first: nobody hears a reply and stops it that fast. A guess. */
        const val AT_ONCE_MS = 1_000L

        /** How long a reply has to be to tell a speaker that answers when it is done from one that is slow. A guess. */
        const val TELLS_MS = 3_000L

        /** How long a reply may take to load. After that the panel plays it from its address, as without a speaker. */
        const val LOAD_MS = 15_000L

        private const val UNAVAILABLE = "unavailable"
        private const val FEATURES = "supported_features"
        private const val CONTENT = "media_content_id"

        /** `MediaPlayerEntityFeature.MEDIA_ANNOUNCE`. */
        private const val ANNOUNCES = 1L shl 20

        /** Who is in a group: Music Assistant's and other integrations' own, Home Assistant's group, and what a universal player uses now. */
        private val MEMBERS = listOf("group_members", "entity_id", "active_child")
        private val PLAYER = Regex("""media_player\.[a-z0-9_]+""")

        /** The state last, so the rest is known when it comes. */
        private val ATTRIBUTES = listOf(FEATURES, CONTENT) + MEMBERS + null
    }
}
