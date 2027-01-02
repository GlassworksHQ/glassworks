package dev.glassworks.voice

import dev.glassworks.esphome.*

/**
 * The wake words the device can detect on its own, as Home Assistant's wake word select offers them
 * ([VoiceEngine] is one: microWakeWord, and legacy openWakeWord models already on the device).
 */
public interface WakeWordCatalog {
    /** Every word the device can listen for. */
    public fun available(): List<WakeWordInfo>

    /** How many words it can listen for at once. */
    public val maxActive: Int get() = 1

    /** The ids of the words it listens for now, as Home Assistant should read them. */
    public fun activeIds(): List<String>

    /**
     * Listens for [ids] from now on (Home Assistant's pick), at most [maxActive]. Home Assistant has two selects on every
     * device and may send two for one place. In any order, and the same one twice when it was picked in both.
     */
    public fun setActive(ids: List<String>)
}

/**
 * Voice assistant over the ESPHome API, mirroring what esphome `voice_assistant.cpp` does for a
 * device with a media player (Home Assistant Voice PE): API audio, TTS played from a URL.
 *
 * ```
 * [local wake word]  dev -> VoiceAssistantRequest{start, flags=USE_VAD, wake_word_phrase, conversation_id}
 *                    HA  -> VoiceAssistantResponse{port=0}      (mic audio is buffered until here)
 *                    dev -> VoiceAssistantAudio{data}...         (16 kHz s16 mono, 80 ms chunks)
 * HA -> RUN_START{url}, STT_START, STT_VAD_START, STT_VAD_END (stop streaming), STT_END{text},
 *       INTENT_START, INTENT_PROGRESS{tts_start_streaming=1} (start playing RUN_START url early),
 *       INTENT_END{conversation_id, continue_conversation}, TTS_START{text}, TTS_END{url}, RUN_END
 * [playback done]    dev -> VoiceAssistantAnnounceFinished{success}   (HA: tts_response_finished)
 *                    continue_conversation=1 -> start again without a wake word (with two active, the request names the
 *                    one that began it: Home Assistant picks the assistant by it)
 * HA -> VoiceAssistantAnnounceRequest{media_id, preannounce_media_id, start_conversation}
 *                    play -> VoiceAssistantAnnounceFinished
 * ```
 * When Home Assistant subscribed with [VoiceSubscribeFlag.WAKE_WORD_AUDIO] (from 2026.12, Next-generation voice in Labs), a
 * wake word it can check goes out as a question first. Nothing is shown, played or paused until it answers:
 * ```
 * dev -> VoiceAssistantRequest{..., wake_word_id, wake_word_audio_bytes, score, cutoff}, VoiceAssistantAudio{the wake word},
 *        VoiceAssistantAudio{live}...                  (at once, without waiting for VoiceAssistantResponse)
 * HA  -> WAKE_WORD_END: the run goes on, Listening   |   WAKE_WORD_REJECTED, no answer in 6 s: it ends without an event
 * ```
 * A tap ([startListening]) or a call for the microphone ends the check, as mute does. The tap's run shows [VoiceEvent.Listening]
 * at once and asks Home Assistant as soon as the old run has ended, 1 s later at most:
 * ```
 * dev -> VoiceAssistantRequest{start=0}      HA -> (error or verdict), RUN_END      dev -> VoiceAssistantRequest{start}
 * ```
 * Pure JVM and thread-safe. Give it to the esphome-api `ApiServer` (`server.voice = controller`) and to
 * the [VoiceInput] (`input.controller = controller`), and call [tick] about once a second.
 *
 * @param send Writes one voice message to the subscribed API connection (`ApiServer.sendVoice`); false if none.
 * @param player Plays the response and announcements.
 * @param wakeWords The words Home Assistant may pick from ([VoiceEngine]).
 * @param emit Every [VoiceEvent], for UI. On the caller's thread: post before touching views.
 * @param resolveUrl Makes a relative media URL from Home Assistant absolute.
 * @param onTimerFinished A voice timer rang: the timer as Home Assistant reported it at its end.
 * @param onTimersChanged Called (off the lock) with a snapshot whenever the set of timers changes.
 * @param maxStreamMs Safety cap on how long one command is streamed.
 * @param clock Milliseconds on a monotonic clock; a test moves it.
 * @param onConfigurationRead Called after each answer to Home Assistant's `VoiceAssistantConfigurationRequest`.
 */
public class VoiceAssistantController(
    private val send: (type: Int, payload: ProtoWriter) -> Boolean,
    private val player: UrlPlayer,
    private val wakeWords: WakeWordCatalog,
    private val emit: (VoiceEvent) -> Unit,
    private val resolveUrl: (String) -> String = { it },
    private val onTimerFinished: (Timer) -> Unit = {},
    private val onTimersChanged: (List<Timer>) -> Unit = {},
    private val maxStreamMs: Long = 15_000L,
    private val clock: () -> Long = ::nowMs,
    private val onConfigurationRead: () -> Unit = {},
) : VoiceSubscriptionHandler {

    /** Where a run stands, as esphome's `voice_assistant.cpp` names its states. */
    public enum class State {
        /** No run: waiting for a wake word. */
        IDLE,
        /** A run was requested; audio is buffered until Home Assistant answers. */
        STARTING,
        /** Streaming the microphone to Home Assistant. */
        STREAMING,
        /** Speech ended: Home Assistant transcribes and answers. */
        AWAITING,
        /** Playing the response. */
        RESPONDING,
        /** Playing an announcement. */
        ANNOUNCING,
    }

    private companion object {
        private const val START_TIMEOUT_MS = 10_000L
        private const val AWAIT_TIMEOUT_MS = 60_000L
        private const val PLAY_TIMEOUT_MS = 10 * 60_000L
        private const val CONVERSATION_TIMEOUT_MS = 300_000L // esphome conversation_timeout default
        private const val QUESTION_MS = 30_000L
        /** Speech this soon after Home Assistant took the run was there before a person could have answered. */
        private const val AT_ONCE_MS = 700L
        // 3 s of 80 ms chunks: covers two END_WAIT_MS waits plus answer latency when a flag change forces a second request.
        private const val MAX_PREROLL_CHUNKS = 38
        private const val CHUNK_BYTES = 2_560 // 80 ms

        /**
         * How long a check may take, from the last byte of the wake word sent. Home Assistant accepts by itself when its
         * checker is slow, after up to 5 s: 1 s to connect, 1 s to start the run, 1 s to send and 2 s for the verdict
         * (voice_support/client.py, 2026.12.4). Giving up earlier would lose a real wake word; waiting shows nothing.
         */
        internal const val CHECK_TIMEOUT_MS = 6_000L
        private const val RESUBSCRIBE_MS = 1_000L

        /** How long a run waits for the end of a stopped check ([ending]). Home Assistant gives its checker 1 s to close. */
        internal const val END_WAIT_MS = 1_000L
        private val IGNORED_ERRORS = setOf("wake-word-timeout", "wake_word_detection_aborted", "no_wake_word")
        private val ERROR_CODE = Regex("[a-z0-9_-]{1,64}")
    }

    /** A voice timer, as Home Assistant reports it. */
    public data class Timer(
        /** Home Assistant's id for it. */
        public val id: String,
        /** Its name, or empty. */
        public val name: String,
        /** Its length, in seconds. */
        public val totalSeconds: Int,
        /** What is left, in seconds, at the last report. */
        public val secondsLeft: Int,
        /** Running (true) or paused. */
        public val active: Boolean,
    )

    private val lock = Any()
    private var subscribed = false
    private var microphoneLent = false
    /** Home Assistant's subscription, when the server tells which one ([VoiceSubscriptionHandler]). */
    @Volatile private var subscription: VoiceSubscription? = null
    /**
     * The subscription that ended in the middle of a run while its connection stayed open, and when: Home Assistant is
     * changing its flags and subscribes again at once ([RESUBSCRIBE_MS]). ESPHome's loop bridges the same gap.
     */
    private var leaving: Pair<VoiceSubscription, Long>? = null
    /** Since when Home Assistant checks the wake word of the current run, or null. The run is [State.STREAMING]. */
    private var checkSince: Long? = null

    /**
     * One request for a run, and what is known of that run. Nothing Home Assistant sends says which one it is about, but the
     * order does (aioesphomeapi's client.py, esphome/assist_satellite.py; 2026.12.4 and dev):
     * - Every request gets one response, in the order of the requests ([startResponse]).
     * - Runs follow each other. A stopped one closes with one RUN_END, an error or a verdict only before it, and the next
     *   run says RUN_START after that. So everything until one of the two is the oldest one's ([ofEndingRun]).
     */
    private class Request(
        val message: ProtoWriter,
        /** Whose run it is, or null when the server doesn't say. */
        var client: VoiceSubscription?,
        /** It began with the wake word's audio: only [client] may hear the rest. */
        val bound: Boolean,
    ) {
        /** It went out. */
        var sent = false
        var answered = false
        /** Its RUN_START came. */
        var started = false
        /** Some of its sound went out. */
        var heard = false
        /** When its client last subscribed anew since it was sent. What came in between was lost, maybe this one's answer. */
        var gapAt: Long? = null
        val gap get() = gapAt != null
        /** Refused, or ended by Home Assistant: nothing more comes of it. */
        var over = false
        /** When it was stopped here, or last had a [gap] that may have swallowed its answer. */
        var stoppedAt = 0L

        /** The next response is this one's, unless an older one still waits for its own. */
        val awaitsAnswer get() = sent && !answered && !gap
    }

    /** The current run's request, or the last one's. */
    private var request: Request? = null

    /**
     * The stopped runs whose RUN_END is still to come from Home Assistant, oldest first: checks, and what mute or an
     * announcement ended.
     *
     * Not every RUN_END comes: dev keeps it to itself once the next request is there. And of two checks stopped in a row, the
     * second waits for the first to close: on dev it is then never heard of, on 2026.12.4 it still starts, and ends. If the
     * first takes nearly [END_WAIT_MS] to close on 2026.12.4, the second can start after a tap's request is answered; the
     * ESPHome voice protocol carries no run id to tell those two runs apart.
     */
    private val ending = ArrayDeque<Request>()

    /**
     * The client that was seen to start a run before it answered the request. dev does unless another run still closes,
     * 2026.12.4 never. So with dev, a check that was answered and hadn't started when it was stopped never starts.
     */
    private var startsFirst: VoiceSubscription? = null

    /** The client of a run whose stop found it between two subscriptions. It goes to its next one. */
    private var stopOwed: VoiceSubscription? = null
    private var state = State.IDLE
    private var stateSince = clock()
    /**
     * The run began while [ending]: its request goes out with the old run's end, or after [END_WAIT_MS]. 2026.12.4 has one
     * audio queue and one task for both. Its sound waits in [preroll].
     */
    private val waiting: Boolean get() = state == State.STARTING && request?.sent == false
    private val preroll = ArrayDeque<ByteArray>()
    private var conversationId = ""
    private var conversationAt = Long.MIN_VALUE / 2
    private var continueConversation = false
    /** The run there is now belongs to the conversation [newConversation] ended: nothing is kept of it. */
    private var conversationOver = false
    /** The wake word that began this conversation, or null: a tap or an announcement did. */
    private var conversationWord: String? = null
    /** The wake word being checked. It becomes [conversationWord] once Home Assistant accepts it. */
    private var checkedWord: String? = null
    /** Since when a question waits for [answerQuestion], or null. The state is [State.IDLE], or a wake word is being checked. */
    private var questionSince: Long? = null
    /** A wake word was heard since then. Even if Home Assistant turns it down, somebody may be about to talk. */
    private var wordWhileAsked = false
    /** Of the run that [answerByItself] began, else null. */
    private var byItself: ((String) -> Boolean)? = null
    /** Somebody spoke as soon as that run began. */
    private var spokeAtOnce = false
    private var runStartUrl: String? = null
    private var streamingTts = false
    private var playGen = 0
    /** The user cancelled the current run: ignore its late events (transcript, response, TTS). */
    private var discardRun = false
    /** The voice pane stopped ([close]): no new run starts, also from a wake word already on its way. */
    private var closed = false
    /**
     * Held while playback starts ([startPlayback]) and while [cancel] and [close] run, so a playback effect
     * collected before them either starts first, and they stop it, or sees them and starts nothing.
     */
    private val playbackStart = Any()
    private val timers = LinkedHashMap<String, Timer>()

    /**
     * Asked first when a wake word fires between runs. True: the app used it for something of its own (a ringing timer it
     * stopped), so nothing else happens with it, no run, no event and nothing sent to Home Assistant. Called on the thread
     * that heard the word, off this controller's lock. [startListening], follow-up questions and Home Assistant's
     * announcements never ask.
     */
    @Volatile public var wakeWordTaken: (() -> Boolean)? = null

    /** Whether the microphone is muted now, from the [VoiceEngine] whose controller this is. */
    @Volatile internal var microphoneMuted: () -> Boolean = { false }

    /** Where the run stands now. Stream the microphone ([onMicAudio]) while [State.STARTING] or [State.STREAMING]. */
    public val currentState: State get() = synchronized(lock) { state }

    /** Home Assistant subscribed to the voice assistant on the API connection. */
    public val isSubscribed: Boolean get() = synchronized(lock) { subscribed }

    /** The last run was begun by [answerByItself], not by a person. In `emit`, it says so for the [VoiceEvent.Listening] there. */
    public val listensByItself: Boolean get() = synchronized(lock) { byItself != null }

    /** The voice timers now. */
    public val activeTimers: List<Timer> get() = synchronized(lock) { timers.values.toList() }

    /** Who asked for the sound before a wake word ([VoiceSubscribeFlag.WAKE_WORD_AUDIO]), while it is connected. */
    internal val wakeWordAudioSubscription: VoiceSubscription?
        get() = subscription?.takeIf { it.flags and VoiceSubscribeFlag.WAKE_WORD_AUDIO != 0 && it.active }

    /** Home Assistant has not said yet whether it heard the wake word: nothing may show, sound or move. */
    internal val checking: Boolean get() = synchronized(lock) { checkSince != null }

    /** Chunks waiting for Home Assistant. None once the microphone's part of a run is over. */
    internal val keptChunks: Int get() = synchronized(lock) { preroll.size }

    private fun setState(s: State) {
        if (s != state) VoiceLog.d("voice: $state -> $s")
        if (s != State.STREAMING) {
            if (checkSince != null) request?.let(::awaitEnd)
            checkSince = null
        }
        if (s != State.STARTING && s != State.STREAMING) preroll.clear() // nobody gets that sound any more
        if (s != State.STARTING && s != State.STREAMING && s != State.AWAITING) leaving = null
        state = s
        stateSince = clock()
    }

    /** [stopped] ends here, and Home Assistant still closes it. */
    private fun awaitEnd(stopped: Request) {
        if (!stopped.sent || stopped.over) return
        stopped.stoppedAt = clock()
        ending.addLast(stopped)
    }

    /** The reply stops here, and its run may still go on: a streamed reply plays before its RUN_END. */
    private fun awaitStreamed() {
        discardRun = true
        request?.let(::awaitEnd)
    }

    /** Side effects collected under the lock and run after it is released. */
    private fun locked(block: MutableList<() -> Unit>.() -> Unit) {
        val fx = ArrayList<() -> Unit>()
        synchronized(lock) { fx.block() }
        for (f in fx) try { f() } catch (t: Throwable) {
            VoiceLog.w("voice effect failed (${t.javaClass.simpleName}) ${t.stackTrace.take(3).joinToString()}")
        }
    }

    // ------------------------------------------------------------------ device side

    /** A local wake word, [phrase], fired: starts a run unless one runs or [wakeWordTaken]. Returns true if a run was requested. */
    public fun onWakeWord(phrase: String): Boolean = !takenByApp() && requestRun(phrase)

    private fun takenByApp(): Boolean {
        val taken = wakeWordTaken ?: return false
        if (synchronized(lock) { state != State.IDLE || closed || microphoneLent }) return false
        return try { taken() } catch (t: Throwable) { VoiceLog.w("wakeWordTaken failed", t); false }
    }

    /**
     * As [onWakeWord], for a word Home Assistant asked to check: [match] goes with the request. If that client left
     * in the meantime, its audio goes nowhere and the run starts as it does without a check. A word [wakeWordTaken]
     * uses up sends nothing at all.
     */
    internal fun onWakeWord(phrase: String, match: WakeWordMatch): Boolean = !takenByApp() && requestRun(phrase, match)

    /**
     * A person tapped the microphone. The run has no wake word and goes straight to listening. It takes the place of a
     * wake word still being checked, which nobody may have said and nothing shows.
     */
    public fun startListening(): Boolean = requestRun(null)

    /**
     * The person wants to answer the question that waits ([VoiceEvent.Question]): listens now, in the same conversation and for
     * the assistant that asked. False if none waits.
     */
    public fun answerQuestion(): Boolean {
        var started = false
        locked {
            if (questionSince == null) return@locked
            stopCheckForTap()
            if (state != State.IDLE) return@locked
            questionSince = null
            started = startRun(null, this, followUp = true)
            if (!started) {
                leaving = null
                add { emit(VoiceEvent.Idle) }
            }
        }
        return started
    }

    /**
     * Listens for the answer to the question that waits without a tap, for an app that has reason to believe that the speaker is
     * quiet by now. False if none waits any more, while the microphone is muted, and from a wake word on, also one that Home
     * Assistant is still checking or has turned down: then the question waits for a person.
     *
     * [ownWords] is for when that was wrong and the microphone hears the reply itself. It is asked about the transcript when
     * somebody spoke the moment the microphone opened. If true, the run is stopped, as far as Home Assistant still can, and the
     * question waits again. It is called with a lock held: be quick, and don't call back.
     */
    public fun answerByItself(ownWords: (String) -> Boolean): Boolean = answerByItself({ true }, ownWords)

    /**
     * As [answerByItself], with a final check that the speaker is still quiet. [canListen] runs under the controller
     * lock just before the run starts. Read the latest state without blocking or calling back into the controller.
     * If it returns false, the question still waits for a person.
     */
    public fun answerByItself(canListen: () -> Boolean, ownWords: (String) -> Boolean): Boolean {
        var started = false
        locked {
            if (questionSince == null || wordWhileAsked || state != State.IDLE || !subscribed || microphoneMuted() || !canListen()) return@locked
            started = startRun(null, this, followUp = true)
            if (started) byItself = ownWords else leaving = null
        }
        return started
    }

    /** A person tapped: a wake word still being checked gives way. */
    private fun stopCheckForTap() {
        if (checkSince == null) return
        val left = leaving
        endCheck("wake word check stopped", stop = true)
        leaving = left // the new run waits for the client to be back, as the check did
    }

    private fun requestRun(phrase: String?, match: WakeWordMatch? = null): Boolean {
        var begun = false
        locked {
            if (phrase == null) stopCheckForTap()
            if (state != State.IDLE) return@locked
            begun = startRun(phrase, this, match)
            if (!begun) leaving = null
        }
        return begun
    }

    /**
     * Claim and wake word compete under the same lock. A live conversation always wins. A wake word still being checked
     * isn't one yet: nobody may have said it, and a call would be declined for it.
     */
    internal fun lendMicrophone(): Boolean = synchronized(lock) {
        if (closed) return false
        if (checkSince != null) endCheck("wake word check stopped", stop = true)
        if (state != State.IDLE) return false
        microphoneLent = true
        true
    }

    internal fun returnMicrophone() = synchronized(lock) { microphoneLent = false }

    /** [followUp]: the assistant asked something, and the answer goes to the same one. */
    private fun startRun(phrase: String?, fx: MutableList<() -> Unit>, match: WakeWordMatch? = null, followUp: Boolean = false): Boolean {
        if (closed || microphoneLent) return false
        if (!subscribed && leaving == null) {
            fx += { emit(VoiceEvent.Error("Home Assistant is not connected")) }
            return false
        }
        val checked = match?.takeIf { it.owner === wakeWordAudioSubscription }
        // A word still to be checked changes neither the conversation nor a question on the screen: nobody may have said it.
        if (checked != null) {
            checkedWord = phrase
            wordWhileAsked = true
        } else {
            if (!followUp) conversationWord = phrase
            questionSince = null
        }
        // Home Assistant picks the assistant by the phrase on every run, and takes the first without one (esphome/
        // assist_satellite.py handle_pipeline_start, 2026.12.4). ESPHome repeats it too. With one word in the first select
        // there is one assistant, and the phrase would only start Home Assistant's 2 s guard against two panels hearing it.
        // That guard can refuse a follow-up that does name its word: when a run with the same phrase began less than 2 s
        // ago, here or on another panel (assist_pipeline accept_wake_word, WAKE_WORD_COOLDOWN). The question is over then,
        // with duplicate_wake_up_detected, and the word has to be said again. Rare, as the reply is played in between, and
        // better than the other assistant getting the answer.
        val named = phrase ?: conversationWord?.takeIf { followUp && wakeWords.activeIds().size > 1 }
        val conv = if (clock() - conversationAt < CONVERSATION_TIMEOUT_MS) conversationId else ""
        val req = ProtoWriter()
            .bool(1, true)
            .string(2, conv)
            .uint32(3, VoiceRequestFlag.USE_VAD)
            .message(4, ProtoWriter().uint32(1, 0).uint32(2, 0).float(3, 1f))
            .string(5, named)
        preroll.clear()
        runStartUrl = null
        streamingTts = false
        continueConversation = false
        conversationOver = false
        discardRun = false
        byItself = null
        spokeAtOnce = false
        // Their ends never came, and won't be mistaken for anything any more.
        ending.removeAll { clock() - it.stoppedAt > START_TIMEOUT_MS }
        val next = Request(req, subscription ?: leaving?.first, bound = checked != null)
        request = next
        if (checked != null) return startCheck(checked, next)
        setState(State.STARTING)
        if (!endWaited()) {
            VoiceLog.i("voice: the run waits for the end of the last one")
            fx += { emit(if (phrase != null) VoiceEvent.WakeDetected else VoiceEvent.Listening) }
            return true
        }
        next.sent = send(Msg.VOICE_ASSISTANT_REQUEST, req)
        if (!next.sent) {
            setState(State.IDLE)
            fx += { emit(VoiceEvent.Error("Could not request a pipeline run")) }
            return false
        }
        VoiceLog.i("voice: requested run (wake word=${phrase != null}, continuing=${conv.isNotEmpty()})")
        fx += { emit(if (phrase != null) VoiceEvent.WakeDetected else VoiceEvent.Listening) }
        return true
    }

    /** Nothing to wait for: the ends of the stopped runs came, or took too long. */
    private fun endWaited(): Boolean = ending.all { clock() - it.stoppedAt >= END_WAIT_MS }

    /** Sends the request that waited, once it may go. While its client changes its flags it stays ([leaving]). */
    private fun sendWaiting(fx: MutableList<() -> Unit>) {
        val next = request ?: return
        if (!waiting || !endWaited() || leaving != null) return
        setState(State.STARTING) // its time limit starts here
        next.sent = send(Msg.VOICE_ASSISTANT_REQUEST, next.message)
        if (next.sent) return
        // A send that finds the connection gone ends the run right here (onSubscribe).
        if (state == State.STARTING) {
            setState(State.IDLE)
            fx += { emit(VoiceEvent.Error("Could not request a pipeline run")) }
        }
    }

    /** True if [type] is about a run that is [ending], and not for the run there is now. */
    private fun ofEndingRun(type: Int, fx: MutableList<() -> Unit>): Boolean {
        if (ending.isEmpty()) return false
        when (type) {
            VoiceEventType.RUN_END -> {
                ending.removeFirst()
                sendWaiting(fx)
            }
            VoiceEventType.RUN_START -> {
                if (ending.first().started) ending.removeFirst() // the next run begins, so that one's end won't come
                val next = ending.firstOrNull()
                val out = state != State.IDLE && !waiting && request !in ending // an announcement plays after a stopped run
                if (next == null || out && (request?.answered == true || neverStarts(next))) {
                    ending.clear() // those never start any more
                    return false
                }
                if (next.awaitsAnswer) startsFirst = next.client
                next.started = true
            }
        }
        return true
    }

    /** The next RUN_START isn't [old]'s: it was lost in a gap or never comes, or Home Assistant works that way ([startsFirst]). */
    private fun neverStarts(old: Request): Boolean =
        old.gapAt?.let { clock() - maxOf(it, old.stoppedAt) >= END_WAIT_MS } == true ||
            old.answered && subscription?.let { startsFirst?.sameClient(it) } == true

    /** Sends the request, the wake word and what followed it, in that order. Without a word to the UI. */
    private fun startCheck(match: WakeWordMatch, next: Request): Boolean {
        next.message.string(6, match.id).uint32(7, match.audio.size).float(8, match.score).float(9, match.cutoff)
        setState(State.STREAMING)
        checkSince = clock()
        next.sent = match.owner.send(Msg.VOICE_ASSISTANT_REQUEST, next.message)
        next.heard = next.sent
        val sent = next.sent && sendPcm(match.owner, match.audio)
        // A send that finds the connection gone ends the run right here (onSubscribe).
        if (sent && checkSince != null) checkSince = clock()
        if (!sent || !sendPcm(match.owner, match.after)) {
            if (checkSince != null) endCheck("no answer to the wake word check", stop = false)
            return false
        }
        VoiceLog.i("voice: requested run (wake word to be checked, ${match.audio.size} bytes)")
        return true
    }

    /** [pcm] in chunks the size of live ones. False once the subscription is gone. */
    private fun sendPcm(to: VoiceSubscription, pcm: ByteArray): Boolean {
        for (from in pcm.indices step CHUNK_BYTES) {
            val chunk = pcm.copyOfRange(from, minOf(pcm.size, from + CHUNK_BYTES))
            if (!to.send(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter().bytes(1, chunk))) return false
        }
        return true
    }

    /**
     * Ends a run whose wake word wasn't accepted, without an event: nothing was shown, so nothing has to go.
     * [stop] tells Home Assistant too, unless it ended the run itself. Late events are ignored ([ending]).
     */
    private fun endCheck(why: String, stop: Boolean) {
        VoiceLog.i("voice: $why")
        if (stop) stopRun()
        discardRun = true
        setState(State.IDLE)
    }

    /** Tells Home Assistant to stop the current run. Between two subscriptions nobody hears it, so the next one gets it. */
    private fun stopRun() {
        val run = request?.takeIf { it.sent } ?: return
        if (!sendRun(Msg.VOICE_ASSISTANT_REQUEST, ProtoWriter())) stopOwed = run.client?.takeIf { it.connected }
    }

    /**
     * The microphone is muted: nothing goes out from here on, so the sound still kept goes. A check ends, and so does a run
     * that sent no sound yet. One that did goes on with what Home Assistant has.
     */
    internal fun onMuted() {
        locked {
            if (questionSince != null) {
                questionSince = null // nobody can answer it
                add { emit(VoiceEvent.Idle) }
            }
            if (checkSince != null) return@locked endCheck("wake word check stopped", stop = true)
            preroll.clear()
            if (state != State.STARTING && state != State.STREAMING) return@locked
            val run = request?.takeIf { !it.heard } ?: return@locked
            VoiceLog.i("voice: muted before any sound was sent")
            stopRun()
            // A send that finds the connection gone ends the run right here (onSubscribe).
            if (state == State.IDLE) return@locked
            awaitEnd(run)
            discardRun = true
            setState(State.IDLE)
            add { emit(VoiceEvent.Idle) }
        }
    }

    /**
     * The microphone doesn't work any more. A run that still listens ends, without an event: what's wrong comes next, from the
     * engine, and takes its place on the screen. What Home Assistant works on or the panel says goes on. True if a run ended.
     */
    internal fun onMicrophoneLost(): Boolean {
        var ended = false
        locked {
            if (questionSince != null) {
                questionSince = null // nobody can answer it
                add { emit(VoiceEvent.Idle) }
            }
            if (state != State.STARTING && state != State.STREAMING) return@locked
            ended = true
            if (checkSince != null) return@locked endCheck("wake word check stopped", stop = true)
            VoiceLog.i("voice: the microphone failed")
            stopRun()
            // A send that finds the connection gone ends the run right here (onSubscribe).
            if (state == State.IDLE) return@locked
            request?.let(::awaitEnd)
            preroll.clear()
            discardRun = true
            setState(State.IDLE)
        }
        return ended
    }

    /** True if it was time. Checked with every chunk and every [tick]. */
    private fun checkTimedOut(): Boolean {
        val since = checkSince ?: return false
        if (clock() - since < CHECK_TIMEOUT_MS) return false
        endCheck("no answer to the wake word check", stop = true)
        return true
    }

    /** To the subscription that heard the wake word, if this run has one, else to whoever is subscribed. */
    private fun sendRun(type: Int, payload: ProtoWriter): Boolean =
        request?.takeIf { it.bound }?.client?.send(type, payload) ?: send(type, payload)

    /** One chunk of 16 kHz s16le mono audio from the microphone (80 ms chunks, as ESPHome sends). */
    public fun onMicAudio(pcm: ByteArray) {
        locked {
            when (state) {
                State.STARTING -> {
                    keepForLater(pcm)
                    sendWaiting(this)
                }
                State.STREAMING -> {
                    if (leftForGood(this) || checkTimedOut()) return@locked
                    // Under the lock, and after what still waits: chunks never overtake each other.
                    keepForLater(pcm)
                    if (leaving != null) return@locked
                    sendKept()
                    if (checkSince == null && clock() - stateSince > maxStreamMs) endStream("max stream ${maxStreamMs} ms", this)
                }
                else -> Unit
            }
        }
    }

    private fun keepForLater(pcm: ByteArray) {
        preroll.addLast(pcm)
        while (preroll.size > MAX_PREROLL_CHUNKS) preroll.removeFirst()
    }

    /**
     * What a send refuses stays: the server drops a subscription just before it says so here ([onSubscribe]), and the chunk
     * goes to the next one. A send that finds the connection gone ends the run right here, and the chunks with it.
     */
    private fun sendKept() {
        while (true) {
            val chunk = preroll.firstOrNull() ?: return
            if (!sendRun(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter().bytes(1, chunk))) return
            request?.heard = true
            preroll.removeFirst()
        }
    }

    /** Stops streaming locally: tells HA the audio ended (`VoiceAssistantAudio{end}` -> handle_stop). */
    private fun endStream(reason: String, fx: MutableList<() -> Unit>) {
        VoiceLog.i("voice: end of stream ($reason)")
        sendRun(Msg.VOICE_ASSISTANT_AUDIO, ProtoWriter().bool(2, true))
        setState(State.AWAITING)
        fx += { emit(VoiceEvent.Thinking) }
    }

    /**
     * The user cancelled (tapped the voice overlay): stop streaming and playback and go idle, like
     * esphome `request_stop()`. Late events of the cancelled run are ignored. Returns true if
     * something was running.
     */
    public fun cancel(): Boolean = synchronized(playbackStart) {
        // After a playback start in progress: it either started, and is stopped here, or saw the cancel.
        var cancelled = false
        locked {
            when (state) {
                State.IDLE -> if (questionSince == null) return@locked
                State.STARTING, State.STREAMING, State.AWAITING -> {
                    stopRun()
                    // A check gets there by itself ([setState]), and a send that finds the connection gone ends the run right here.
                    if (checkSince == null && state != State.IDLE) request?.let(::awaitEnd)
                }
                State.RESPONDING, State.ANNOUNCING -> {
                    if (state == State.RESPONDING) awaitStreamed()
                    playGen++ // the player's onDone (stopped) is ignored
                    send(Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED, ProtoWriter().bool(1, false))
                    add { player.stop() }
                }
            }
            VoiceLog.i("voice: cancelled by the user in $state")
            cancelled = true
            discardRun = true
            continueConversation = false
            questionSince = null
            streamingTts = false
            setState(State.IDLE)
            add { emit(VoiceEvent.Idle) }
        }
        cancelled
    }

    /**
     * The voice pane stops (voice turned off, or the panel stopping): from now on no run starts, and the
     * current one ends as [cancel] ends it, so its Idle resumes the music and lets go of the speaker.
     * Unlike [cancel], which the person uses between runs, this controller takes no run again.
     */
    public fun close(): Boolean {
        locked { closed = true }
        return cancel() // waits for a playback start in progress, as every cancel does
    }

    /**
     * Somebody else has the device now: the next run is the first of a new conversation, and a question that waits for its
     * answer is over. What plays or listens goes on to its end, and a reply has no follow-up. An announcement that asks for an
     * answer still gets one: that question is the home's.
     */
    public fun newConversation() {
        locked {
            conversationId = ""
            conversationAt = Long.MIN_VALUE / 2
            conversationWord = null
            continueConversation = false
            conversationOver = true
            if (questionSince == null) return@locked
            questionSince = null
            add { emit(VoiceEvent.Idle) }
        }
    }

    /** Call about once a second: the watchdogs end a run that stalls, and timers count down. */
    public fun tick() {
        locked {
            if (leftForGood(this)) return@locked
            val age = clock() - stateSince
            when (state) {
                State.STARTING -> if (waiting) sendWaiting(this) else if (age > START_TIMEOUT_MS) {
                    setState(State.IDLE)
                    add { emit(VoiceEvent.Error("Home Assistant did not start the pipeline")) }
                }
                // A check has its own deadline; the command's time starts when it is accepted.
                State.STREAMING -> if (!checkTimedOut() && checkSince == null && age > maxStreamMs) endStream("max stream ${maxStreamMs} ms", this)
                State.AWAITING -> if (age > AWAIT_TIMEOUT_MS) {
                    setState(State.IDLE)
                    add { emit(VoiceEvent.Idle) }
                }
                State.RESPONDING, State.ANNOUNCING -> if (age > PLAY_TIMEOUT_MS) {
                    playGen++
                    send(Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED, ProtoWriter().bool(1, false))
                    setState(State.IDLE)
                    add { player.stop(); emit(VoiceEvent.Idle) }
                }
                State.IDLE -> questionSince?.let {
                    if (clock() - it < QUESTION_MS) return@locked
                    questionSince = null
                    add { emit(VoiceEvent.Idle) }
                }
            }
        }
    }

    // ------------------------------------------------------------------ from Home Assistant

    /** Home Assistant subscribed to (or left) the voice assistant on the API connection. */
    override fun onSubscribe(subscribed: Boolean) {
        locked {
            this@VoiceAssistantController.subscribed = subscribed
            if (!subscribed) {
                endRunOfLostClient(this)
                ending.clear()
            }
        }
    }

    private fun endRunOfLostClient(fx: MutableList<() -> Unit>) {
        if (checkSince != null) {
            endCheck("no answer to the wake word check", stop = false)
        } else if (state in setOf(State.STARTING, State.STREAMING, State.AWAITING)) {
            setState(State.IDLE)
            fx += { emit(VoiceEvent.Idle) }
        }
    }

    /** True if Home Assistant unsubscribed and didn't come back in time: the run ends. */
    private fun leftForGood(fx: MutableList<() -> Unit>): Boolean {
        val (_, since) = leaving ?: return false
        if (clock() - since < RESUBSCRIBE_MS) return false
        endRunOfLostClient(fx)
        return true
    }

    /**
     * As above, but a run goes on when the same connection subscribes again, which is how Home Assistant changes its
     * flags. A new [subscription] from another client ends the run of the one before it, also when their calls cross.
     */
    override fun onSubscribe(subscription: VoiceSubscription, subscribed: Boolean) {
        locked {
            val current = this@VoiceAssistantController.subscription
            if (subscribed) {
                if (!subscription.active || subscription === current) return@locked
                leftForGood(this) // back too late: the old run is over, this subscription starts afresh
                val before = leaving?.first ?: current
                this@VoiceAssistantController.subscription = subscription
                if (before != null && !subscription.sameClient(before)) endRunOfLostClient(this)
                leaving = null
                ending.removeAll { it.client?.sameClient(subscription) == false } // their ends won't be heard here
                this@VoiceAssistantController.subscribed = true
                val owed = stopOwed
                stopOwed = null
                if (owed?.sameClient(subscription) == true) subscription.send(Msg.VOICE_ASSISTANT_REQUEST, ProtoWriter())
                afterGap(subscription)
                if (state == State.STREAMING) sendKept() // last: it can end this subscription ([sendKept])
            } else {
                if (subscription !== current) return@locked
                this@VoiceAssistantController.subscribed = false
                this@VoiceAssistantController.subscription = null
                if (!subscription.connected) endRunOfLostClient(this)
                else if (state == State.STARTING || state == State.STREAMING || state == State.AWAITING) leaving = subscription to clock()
            }
        }
    }

    /**
     * The same client subscribed anew, as [to]. What it sent in between is lost, so nobody knows any more how many old
     * answers are still to come: a request counts on its own answer only if it goes out after [END_WAIT_MS] from here.
     */
    private fun afterGap(to: VoiceSubscription) {
        val unsure = ending.any { it.awaitsAnswer }
        for (old in ending) {
            if (!old.answered) old.stoppedAt = clock()
            old.gapAt = clock() // an answered one can still start for a moment ([neverStarts])
        }
        val run = request?.takeIf { it.client?.sameClient(to) == true } ?: return
        run.client = to
        if (!run.sent) return
        run.gapAt = clock()
        // Without an unanswered older run (!unsure), keep this request: in HA 2026.12.4 and dev unsubscribe and
        // subscribe go out back to back, so a tap's lone answer isn't lost in between (if one ever were, START_TIMEOUT_MS ends it).
        if (!unsure || state != State.STARTING || run.answered) return
        // The next answer may be a stopped run's or this one's. So this one is stopped too, and asked for again.
        stopRun()
        if (state != State.STARTING) return // the connection is gone
        awaitEnd(run)
        request = Request(run.message, to, bound = false)
    }

    /** As the call without [subscription], for the one subscribed now. */
    override fun onStartResponse(subscription: VoiceSubscription, port: Int, error: Boolean): Unit = startResponse(subscription, port, error)

    /** As the call without [subscription], for the one subscribed now. */
    override fun onEvent(subscription: VoiceSubscription, type: Int, data: Map<String, String>): Unit = event(subscription, type, data)

    /** Home Assistant answered a run request: stream the buffered audio, or end the run on [error]. */
    override fun onStartResponse(port: Int, error: Boolean): Unit = startResponse(null, port, error)

    /** [from]: who sent it, or null when the server doesn't say. Checked under the lock: a newer client can't take over in between. */
    private fun startResponse(from: VoiceSubscription?, port: Int, error: Boolean) {
        locked {
            if (from != null && from !== subscription) return@locked
            ending.firstOrNull { it.awaitsAnswer }?.let { old ->
                old.answered = true
                if (error) { // no run began, so none ends
                    ending.remove(old)
                    sendWaiting(this)
                }
                return@locked
            }
            if (waiting) return@locked // not asked yet
            request?.answered = true
            if (error && checkSince != null) {
                // Only ignore a refusal after a flag change when an unanswered older run also crossed the gap (or this
                // check already started); otherwise no older answer can still arrive, so this check itself was refused.
                if (request?.gap == true && (ending.any { !it.answered } || request?.started == true)) return@locked
                request?.over = true
                endCheck("Home Assistant could not check the wake word", stop = false)
            }
            if (state != State.STARTING) return@locked
            if (port != 0) VoiceLog.w("voice: HA offered UDP audio on port $port; streaming over the API instead")
            if (error) {
                setState(State.IDLE)
                add { emit(VoiceEvent.Error("Home Assistant could not start the pipeline")) }
                return@locked
            }
            setState(State.STREAMING)
            sendKept()
            if (state == State.STREAMING) add { emit(VoiceEvent.Listening) }
        }
    }

    /** One event of the Assist run (STT, intent, TTS, run end, errors), as esphome handles it. */
    override fun onEvent(type: Int, data: Map<String, String>): Unit = event(null, type, data)

    /** [from]: as in [startResponse]. */
    private fun event(from: VoiceSubscription?, type: Int, data: Map<String, String>) {
        locked {
            if (from != null && from !== subscription) return@locked
            val alone = ending.isEmpty()
            if (ofEndingRun(type, this)) return@locked
            if (checkSince != null && type != VoiceEventType.RUN_START) {
                onCheckEvent(type, data, this)
                return@locked
            }
            when (type) {
                VoiceEventType.RUN_START -> {
                    request?.let {
                        // A run with a flag-change gap (!awaitsAnswer) does not teach startsFirst: we cannot tell an
                        // answer lost in the gap from RUN_START arriving first. The next run without a gap teaches it.
                        if (alone && state != State.IDLE && it.awaitsAnswer) startsFirst = it.client
                        it.started = true
                    }
                    runStartUrl = data["url"]?.takeIf { it.isNotEmpty() }
                    streamingTts = false
                }
                VoiceEventType.STT_VAD_START -> spokeAtOnce = state == State.STREAMING && clock() - stateSince < AT_ONCE_MS
                VoiceEventType.STT_VAD_END -> if (state == State.STREAMING || state == State.STARTING) {
                    setState(State.AWAITING)
                    add { emit(VoiceEvent.Thinking) }
                }
                VoiceEventType.STT_END -> {
                    val text = data["text"].orEmpty()
                    if (discardRun) return@locked
                    if (spokeAtOnce && byItself?.invoke(text) == true) return@locked askAgain(this)
                    add { emit(VoiceEvent.Heard(text)) }
                    if (state == State.STREAMING || state == State.STARTING) {
                        setState(State.AWAITING)
                        add { emit(VoiceEvent.Thinking) }
                    }
                }
                VoiceEventType.INTENT_PROGRESS -> {
                    val url = runStartUrl
                    if (data["tts_start_streaming"] == "1" && url != null && !streamingTts && !discardRun && player.streamsReplies) {
                        streamingTts = true
                        playResponse(url, this)
                    }
                }
                VoiceEventType.INTENT_END -> {
                    if (conversationOver) return@locked
                    data["conversation_id"]?.let { conversationId = it; conversationAt = clock() }
                    continueConversation = data["continue_conversation"] == "1"
                }
                VoiceEventType.TTS_START -> {
                    val text = data["text"].orEmpty()
                    if (!discardRun) add { emit(VoiceEvent.Reply(text, announcement = false)) }
                }
                VoiceEventType.TTS_END -> {
                    val url = data["url"]?.takeIf { it.isNotEmpty() }
                    if (url != null && !streamingTts && state != State.RESPONDING && !discardRun) playResponse(url, this)
                }
                VoiceEventType.RUN_END -> {
                    request?.over = true
                    // No TTS ("never mind") or the run ended early.
                    if (state == State.STARTING || state == State.STREAMING || state == State.AWAITING) {
                        setState(State.IDLE)
                        add { emit(VoiceEvent.Idle) }
                    }
                }
                VoiceEventType.ERROR -> {
                    val code = data["code"].orEmpty()
                    if (code in IGNORED_ERRORS) return@locked
                    val message = data["message"].orEmpty()
                    VoiceLog.w("voice: pipeline error ${code.takeIf(ERROR_CODE::matches) ?: "unknown"}")
                    if (state == State.STARTING || state == State.STREAMING || state == State.AWAITING) {
                        if (state != State.AWAITING) stopRun()
                        if (checkSince == null && state != State.IDLE) request?.let(::awaitEnd)
                        discardRun = true
                        setState(State.IDLE)
                        add { emit(VoiceEvent.Error("$code: $message")) }
                    }
                }
                else -> Unit // STT_START, INTENT_START, WAKE_WORD_*, TTS_STREAM_*
            }
        }
    }

    /** Before the verdict. STT_START and the rest say nothing about the wake word. */
    private fun onCheckEvent(type: Int, data: Map<String, String>, fx: MutableList<() -> Unit>) {
        when (type) {
            VoiceEventType.WAKE_WORD_END -> if (!checkTimedOut()) {
                VoiceLog.i("voice: wake word accepted")
                checkSince = null
                conversationWord = checkedWord
                questionSince = null
                stateSince = clock() // the command starts here, and its time limit with it
                fx += { emit(VoiceEvent.Listening) } // no WakeDetected: its chime would be in the command
            }
            VoiceEventType.WAKE_WORD_REJECTED -> endCheck("wake word rejected", stop = false)
            VoiceEventType.RUN_END -> {
                request?.over = true
                endCheck("no answer to the wake word check", stop = false)
            }
            VoiceEventType.ERROR -> {
                val code = data["code"].orEmpty()
                if (code !in IGNORED_ERRORS) endCheck("wake word check failed (${code.takeIf(ERROR_CODE::matches) ?: "unknown"})", stop = true)
            }
        }
    }

    /** The panel heard the reply itself: the run stops, and the question waits for a person. */
    private fun askAgain(fx: MutableList<() -> Unit>) {
        VoiceLog.i("voice: heard the reply itself, the question waits again")
        stopRun()
        if (state == State.IDLE) return // the connection is gone, and the run with it
        request?.let(::awaitEnd)
        discardRun = true
        setState(State.IDLE)
        ask()
        fx += { emit(VoiceEvent.Question) }
    }

    /** A question waits from now on. */
    private fun ask() {
        questionSince = clock()
        wordWhileAsked = false
    }

    private fun playResponse(url: String, fx: MutableList<() -> Unit>) {
        if (closed) return
        val gen = ++playGen
        setState(State.RESPONDING)
        val resolved = resolveUrl(url)
        fx += {
            startPlayback(gen) {
                emit(VoiceEvent.Speaking)
                player.playReply(resolved) { end -> onPlaybackDone(gen, end, startConversation = false) }
            }
        }
    }

    /**
     * Effect: starts the playback of [gen], and the events that go with it, unless the run was cancelled or the controller
     * closed since the effect was collected.
     */
    private fun startPlayback(gen: Int, start: () -> Unit) {
        synchronized(playbackStart) {
            if (synchronized(lock) { closed || gen != playGen }) return
            start()
        }
    }

    private fun onPlaybackDone(gen: Int, end: ReplyEnd, startConversation: Boolean) {
        locked {
            if (gen != playGen) return@locked
            // ESPHome sends this after media-player playback, for TTS responses as well.
            send(Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED, ProtoWriter().bool(1, end != ReplyEnd.FAILED))
            val followUp = state == State.RESPONDING && continueConversation
            // Muted, there is nobody to listen to. Mute that comes just after this ends the new run ([onMuted]).
            val again = (startConversation || followUp) && !microphoneMuted()
            setState(State.IDLE)
            if (again && followUp && end == ReplyEnd.UNSURE && !closed) {
                ask()
                add { emit(VoiceEvent.Question) }
            } else if (!(again && end == ReplyEnd.QUIET && startRun(null, this, followUp = followUp))) {
                add { emit(VoiceEvent.Idle) }
            }
        }
    }

    /** Home Assistant asks for an announcement: play it, then start a conversation if [startConversation]. */
    override fun onAnnounce(mediaId: String, text: String, preannounceMediaId: String, startConversation: Boolean) {
        locked {
            if (mediaId.isEmpty() || closed) {
                send(Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED, ProtoWriter().bool(1, false))
                return@locked
            }
            questionSince = null // the announcement takes its place on the screen
            when (state) {
                State.STARTING, State.STREAMING, State.AWAITING -> {
                    stopRun()
                    // A check gets there by itself ([setState]), and a send that finds the connection gone ends the run right here.
                    if (checkSince == null && state != State.IDLE) request?.let(::awaitEnd)
                    discardRun = true
                }
                // No VoiceAssistantAnnounceFinished for the sound it cuts off: that message says nothing of which one it means,
                // so Home Assistant would take it for this announcement's. The one at its end answers both.
                State.RESPONDING -> awaitStreamed()
                State.ANNOUNCING, State.IDLE -> Unit
            }
            val gen = ++playGen
            setState(State.ANNOUNCING)
            val urls = listOf(preannounceMediaId, mediaId).filter { it.isNotEmpty() }.map(resolveUrl)
            add {
                startPlayback(gen) {
                    emit(VoiceEvent.Reply(text, announcement = true))
                    emit(VoiceEvent.Speaking)
                    player.play(urls) { ok -> onPlaybackDone(gen, if (ok) ReplyEnd.QUIET else ReplyEnd.FAILED, startConversation) }
                }
            }
        }
    }

    /** A voice timer started, changed, was cancelled or rang. */
    override fun onTimer(type: Int, id: String, name: String, totalSeconds: Int, secondsLeft: Int, active: Boolean) {
        locked {
            val t = Timer(id, name, totalSeconds, secondsLeft, active)
            VoiceLog.i("voice: timer event $type")
            when (type) {
                TimerEventType.STARTED, TimerEventType.UPDATED -> timers[id] = t
                TimerEventType.CANCELLED -> timers.remove(id)
                TimerEventType.FINISHED -> {
                    timers.remove(id)
                    add { onTimerFinished(t) }
                }
            }
            val snapshot = timers.values.toList()
            add { onTimersChanged(snapshot) }
        }
    }

    /** The wake words on offer and the active ones, for Home Assistant's wake word select. */
    override fun configuration(): VoiceConfiguration =
        VoiceConfiguration(wakeWords.available(), wakeWords.activeIds(), wakeWords.maxActive).also { onConfigurationRead() }

    /** Home Assistant picked the wake words to listen for. */
    override fun setActiveWakeWords(ids: List<String>) {
        VoiceLog.i("voice: HA set active wake words (${ids.size})")
        // All of them: which one a one-word panel keeps depends on the select it is from, not on its place in the list.
        wakeWords.setActive(ids)
    }
}
