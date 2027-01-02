package dev.glassworks.voice

import dev.glassworks.esphome.*
import dev.glassworks.voice.VoiceAssistantController.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class VoiceAssistantControllerTest {

    private val sent = ArrayList<Pair<Int, ProtoMessage>>()
    private val events = ArrayList<VoiceEvent>()
    private val played = ArrayList<List<String>>()
    private var pendingDone: ((Boolean) -> Unit)? = null
    private var stops = 0
    private var now = 0L

    private val controller = VoiceAssistantController(
        send = { t, p -> sent += t to ProtoMessage(p.toByteArray()); true },
        player = object : UrlPlayer {
            override fun play(urls: List<String>, onDone: (Boolean) -> Unit) { played += urls; pendingDone = onDone }
            override fun stop() { stops++ }
        },
        wakeWords = object : WakeWordCatalog {
            override fun available() = emptyList<WakeWordInfo>()
            override fun activeIds() = emptyList<String>()
            override fun setActive(ids: List<String>) {}
        },
        emit = { events += it },
        onTimerFinished = { timer -> throw IllegalStateException(timer.name, IllegalArgumentException("private-cause")) },
        clock = { now },
    )

    @Test fun aClaimNeverInterruptsOrQueuesBehindAConversation() {
        startRun()
        assertFalse(controller.lendMicrophone())
        controller.cancel()
        assertTrue(controller.onWakeWord("Again"))
        assertFalse(controller.lendMicrophone())
        controller.cancel()
        assertTrue(controller.lendMicrophone())
        assertFalse(controller.onWakeWord("Late frame"))
        controller.returnMicrophone()
        assertTrue(controller.onWakeWord("Ready"))
    }

    private fun requests() = sent.filter { it.first == Msg.VOICE_ASSISTANT_REQUEST }.map { it.second }

    @Test fun tappingListenStartsOneRunWithoutAWakeWordOrChime() {
        controller.onSubscribe(true)
        assertTrue(controller.startListening())
        assertFalse(controller.startListening())
        assertEquals("", requests().single().string(5))
        assertEquals(listOf(VoiceEvent.Listening), events)
        controller.close()
        assertFalse(controller.startListening())
    }

    private fun startRun() {
        controller.onSubscribe(true)
        assertTrue(controller.onWakeWord("Hey Jarvis"))
        controller.onStartResponse(0, false)
        assertEquals(State.STREAMING, controller.currentState)
    }

    /**
     * #210 review: the voice pane stopping closes its controller. The run ends with Idle, as a cancel
     * does, and a wake word still on its way starts nothing, unlike after the person's cancel.
     */
    @Test
    fun closedItEndsTheRunAndTakesNoOther() {
        startRun()
        events.clear()
        assertTrue(controller.close())
        assertEquals(VoiceEvent.Idle, events.last())
        val requests = requests().size
        assertFalse("no run after close", controller.onWakeWord("Hey Jarvis"))
        assertEquals(requests, requests().size)
        assertEquals(State.IDLE, controller.currentState)
    }

    /** #210 review: a closed controller plays nothing Home Assistant sends after it, a response or an announcement. */
    @Test
    fun closedItPlaysNoResponseAndNoAnnouncement() {
        controller.onSubscribe(true)
        controller.close()
        events.clear()
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/t.mp3"))
        assertEquals("not left responding with nothing to play", State.IDLE, controller.currentState)
        controller.onAnnounce("http://ha/a.mp3", "Dinner is ready", "", startConversation = false)
        assertEquals(State.IDLE, controller.currentState)
        assertTrue("nothing played: $played", played.isEmpty())
        assertTrue("no Speaking: $events", events.none { it == VoiceEvent.Speaking })
        assertFalse("the announcement is answered as not played",
            sent.last { it.first == Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED }.second.bool(1))
    }

    /**
     * #210 review: an announcement's playback effect is collected, then the pane closes the controller
     * before the effect runs. Either the playback starts first and the close stops it, or it doesn't
     * start: the last word is Idle, so the speaker is released and paused music resumes.
     */
    @Test
    fun aCloseRacingAPlaybackStartEndsIdle() = racePlaybackStart({ it.close() })

    /**
     * #210 review: the person cancels while an announcement's playback is starting, then voice is turned
     * off. The cancel waits for the start, then stops it; nothing is left playing with the speaker claimed.
     */
    @Test
    fun aCancelRacingAPlaybackStartEndsIdle() = racePlaybackStart({ it.cancel() }, { it.close() })

    /**
     * Pauses an announcement's playback effect in its first event, after the controller's lock was
     * released, runs each of [actions] on its own thread in turn, then lets the effect go on.
     */
    private fun racePlaybackStart(vararg actions: (VoiceAssistantController) -> Unit) {
        val log = java.util.Collections.synchronizedList(ArrayList<String>())
        val inReply = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val c = VoiceAssistantController(
            send = { _, _ -> true },
            player = object : UrlPlayer {
                override fun play(urls: List<String>, onDone: (Boolean) -> Unit) { log += "play" }
                override fun stop() { log += "stop" }
            },
            wakeWords = object : WakeWordCatalog {
                override fun available() = emptyList<WakeWordInfo>()
                override fun activeIds() = emptyList<String>()
                override fun setActive(ids: List<String>) {}
            },
            emit = { e ->
                if (e is VoiceEvent.Reply) { inReply.countDown(); release.await(5, java.util.concurrent.TimeUnit.SECONDS) }
                log += e.javaClass.simpleName
            },
            clock = { now },
        )
        c.onSubscribe(true)
        val announcer = Thread { c.onAnnounce("http://ha/a.mp3", "Dinner is ready", "", startConversation = false) }.apply { start() }
        assertTrue(inReply.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val threads = actions.map { a ->
            Thread { a(c) }.apply {
                start()
                // In turn: each has run to its end, or waits for the playback start.
                val end = System.currentTimeMillis() + 2_000
                while (isAlive && state != Thread.State.BLOCKED && System.currentTimeMillis() < end) Thread.sleep(5)
            }
        }
        release.countDown()
        announcer.join(5_000)
        threads.forEach { it.join(5_000) }
        val last = log.lastOrNull { it == "Idle" || it == "Speaking" }
        assertEquals("the voice run ends Idle: $log", "Idle", last)
        if ("play" in log) assertTrue("a playback that started is stopped: $log", log.lastIndexOf("stop") > log.indexOf("play"))
    }

    @Test
    fun aCancelledRunLeavesTheNextOneFree() {
        startRun()
        assertTrue(controller.cancel())
        assertTrue(controller.onWakeWord("Hey Jarvis"))
    }

    /** #5333: a wake word the app used (a ringing timer it stopped) leaves no trace, and the next one runs. */
    @Test
    fun aWakeWordTheAppTookStartsNothingAndTheNextOneRuns() {
        controller.onSubscribe(true)
        var asked = 0
        controller.wakeWordTaken = { ++asked == 1 }
        assertFalse(controller.onWakeWord("Hey Jarvis"))
        assertEquals("nothing sent: $sent", 0, sent.size)
        assertEquals("nothing shown or played: $events", 0, events.size)
        assertEquals(State.IDLE, controller.currentState)
        assertTrue(controller.onWakeWord("Hey Jarvis"))
        assertEquals("Hey Jarvis", requests().single().string(5))
        assertEquals(listOf(VoiceEvent.WakeDetected), events)
        assertEquals(2, asked)
    }

    /** With Home Assistant away a timer can still be stopped: no "not connected" error for a word that wasn't for it. */
    @Test
    fun theAppIsAskedWithoutHomeAssistantToo() {
        controller.wakeWordTaken = { true }
        assertFalse(controller.onWakeWord("Hey Jarvis"))
        assertEquals(0, events.size)
    }

    /** The talk button, Home Assistant's start_conversation and a follow-up question are for Assist, whatever else shows. */
    @Test
    fun onlyAWakeWordCanBeTaken() {
        controller.onSubscribe(true)
        controller.wakeWordTaken = { throw AssertionError("asked") }
        assertTrue(controller.startListening())
        controller.cancel()
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        controller.onAnnounce("http://ha/a.mp3", "Close the garage?", "", startConversation = true)
        pendingDone!!(true)
        assertEquals("start_conversation listens", State.STARTING, controller.currentState)
        controller.onStartResponse(0, false)
        controller.onEvent(VoiceEventType.INTENT_END, mapOf("continue_conversation" to "1"))
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/t.mp3"))
        pendingDone!!(true)
        assertEquals("a follow-up question listens", State.STARTING, controller.currentState)
    }

    /** During a run the word isn't asked about: the run goes on. Nor once the pane closed, or while a camera has the microphone. */
    @Test
    fun aRunGoesOnAndAWakeWordThatCouldNotRunIsNotTaken() {
        var asked = 0
        startRun()
        controller.wakeWordTaken = { asked++; true }
        assertFalse(controller.onWakeWord("Hey Jarvis"))
        assertEquals(State.STREAMING, controller.currentState)
        controller.cancel()
        assertTrue(controller.lendMicrophone())
        assertFalse(controller.onWakeWord("Hey Jarvis"))
        controller.returnMicrophone()
        controller.close()
        assertFalse(controller.onWakeWord("Hey Jarvis"))
        assertEquals(0, asked)
    }

    @Test
    fun aFailingAppLeavesTheWakeWordToAssist() {
        controller.onSubscribe(true)
        controller.wakeWordTaken = { throw IllegalStateException("broken") }
        assertTrue(controller.onWakeWord("Hey Jarvis"))
        controller.cancel()
        controller.wakeWordTaken = { throw NoClassDefFoundError("broken") } // an Error must not end the microphone's thread
        assertTrue(controller.onWakeWord("Hey Jarvis"))
    }

    @Test
    fun wakeWithoutHomeAssistantIsAnError() {
        assertFalse(controller.onWakeWord("Hey Jarvis"))
        assertTrue(events.single() is VoiceEvent.Error)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun prerollIsFlushedWhenHomeAssistantStarts() {
        controller.onSubscribe(true)
        controller.onWakeWord("Hey Jarvis")
        repeat(3) { controller.onMicAudio(ByteArray(2560)) }
        assertTrue(sent.none { it.first == Msg.VOICE_ASSISTANT_AUDIO })
        controller.onStartResponse(0, false)
        assertEquals(3, sent.count { it.first == Msg.VOICE_ASSISTANT_AUDIO })
    }

    @Test
    fun runEndWithoutTtsGoesIdle() {
        startRun()
        controller.onEvent(VoiceEventType.STT_VAD_END, emptyMap())
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        assertEquals(State.IDLE, controller.currentState)
        assertEquals(VoiceEvent.Idle, events.last())
    }

    @Test
    fun pipelineErrorStopsStreaming() {
        startRun()
        controller.onEvent(VoiceEventType.ERROR, mapOf("code" to "stt-no-text-recognized", "message" to "No text"))
        assertEquals(State.IDLE, controller.currentState)
        assertFalse("stop request sent", requests().last().bool(1))
        assertTrue(events.last() is VoiceEvent.Error)
    }

    @Test
    fun maxStreamSendsEndOfAudio() {
        startRun()
        now += 16_000
        controller.tick()
        assertEquals(State.AWAITING, controller.currentState)
        assertTrue(sent.last().first == Msg.VOICE_ASSISTANT_AUDIO && sent.last().second.bool(2))
    }

    @Test
    fun continueConversationStartsAgainWithoutWakeWord() {
        startRun()
        controller.onEvent(VoiceEventType.STT_END, mapOf("text" to "set a timer"))
        controller.onEvent(
            VoiceEventType.INTENT_END,
            mapOf("conversation_id" to "c1", "continue_conversation" to "1"),
        )
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/t.mp3"))
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        assertEquals(State.RESPONDING, controller.currentState)
        pendingDone!!(true)
        assertTrue(sent.any { it.first == Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED && it.second.bool(1) })
        assertEquals(State.STARTING, controller.currentState)
        val again = requests().last()
        assertTrue(again.bool(1))
        assertEquals("c1", again.string(2))
        assertEquals("", again.string(5)) // no wake word phrase
        assertEquals(listOf(listOf("http://ha/t.mp3")), played)
    }

    // ---------------------------------------------------------------- texts and cancel (voice overlay)

    @Test
    fun transcriptAndResponseTextAreEmitted() {
        startRun()
        controller.onEvent(VoiceEventType.STT_END, mapOf("text" to "turn off the lights"))
        controller.onEvent(VoiceEventType.TTS_START, mapOf("text" to "Turned off the lights"))
        assertTrue(VoiceEvent.Heard("turn off the lights") in events)
        assertTrue(VoiceEvent.Reply("Turned off the lights", announcement = false) in events)
        assertTrue(events.indexOf(VoiceEvent.Heard("turn off the lights")) < events.indexOf(VoiceEvent.Thinking))
    }

    @Test
    fun speechAndMediaStayOutOfLogsButStillReachThePlayerAndOverlay() {
        val response = "https://homeassistant.local/response.mp3?example=private-response"
        val chime = "https://homeassistant.local/chime.mp3?example=private-chime"
        val message = "https://homeassistant.local/message.mp3?example=private-message"
        val output = ByteArrayOutputStream()
        val previous = System.out
        try {
            System.setOut(PrintStream(output))
            startRun()
            controller.onEvent(VoiceEventType.STT_END, mapOf("text" to "private-transcript"))
            controller.onEvent(VoiceEventType.TTS_START, mapOf("text" to "private-reply"))
            controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to response))
            pendingDone!!(true)
            controller.onAnnounce(message, "private-announcement", chime, startConversation = false)
            controller.onTimer(TimerEventType.STARTED, "private-id", "private-timer", 30, 30, true)
            controller.onTimer(TimerEventType.FINISHED, "private-id", "private-timer", 30, 0, false)
            controller.onEvent(VoiceEventType.ERROR, mapOf("code" to "stt_failed-2", "message" to "cannot play $message"))
            controller.onEvent(VoiceEventType.ERROR, mapOf("code" to message))
            controller.onEvent(VoiceEventType.ERROR, mapOf("code" to "private-" + "a".repeat(60)))
        } finally {
            System.setOut(previous)
        }
        assertEquals(listOf(listOf(response), listOf(chime, message)), played)
        assertTrue(VoiceEvent.Reply("private-announcement", announcement = true) in events)
        val log = output.toString()
        assertTrue(log.contains("Glassworks.Voice"))
        assertTrue(log.contains("stt_failed-2"))
        assertTrue(log.contains("IllegalStateException"))
        assertTrue(log.contains("VoiceAssistantControllerTest"))
        assertFalse(log.contains("private-"))
        assertFalse(log.contains("homeassistant.local"))
    }

    @Test
    fun announcementTextComesBeforeSpeaking() {
        controller.onSubscribe(true)
        controller.onAnnounce("http://ha/a.mp3", "Dinner is ready", "", startConversation = false)
        assertEquals(listOf(VoiceEvent.Reply("Dinner is ready", announcement = true), VoiceEvent.Speaking), events)
    }

    @Test
    fun cancelWhileStreamingStopsTheRunAndIgnoresItsLateEvents() {
        startRun()
        controller.onEvent(VoiceEventType.RUN_START, mapOf("url" to "http://ha/stream.mp3"))
        assertTrue(controller.cancel())
        assertEquals(State.IDLE, controller.currentState)
        assertFalse("stop request sent", requests().last().bool(1))
        assertEquals(VoiceEvent.Idle, events.last())
        // No more audio goes to HA, and a late transcript/response is neither shown nor played.
        val audio = sent.count { it.first == Msg.VOICE_ASSISTANT_AUDIO }
        controller.onMicAudio(ByteArray(2560))
        assertEquals(audio, sent.count { it.first == Msg.VOICE_ASSISTANT_AUDIO })
        val n = events.size
        controller.onEvent(VoiceEventType.STT_END, mapOf("text" to "late"))
        controller.onEvent(VoiceEventType.INTENT_PROGRESS, mapOf("tts_start_streaming" to "1"))
        controller.onEvent(VoiceEventType.TTS_START, mapOf("text" to "late"))
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/t.mp3"))
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        assertEquals(n, events.size)
        assertTrue(played.isEmpty())
        assertFalse(controller.cancel()) // nothing left to cancel
        // The next run works normally again.
        assertTrue(controller.onWakeWord("Hey Jarvis"))
        controller.onStartResponse(0, false)
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/t2.mp3"))
        assertEquals(listOf(listOf("http://ha/t2.mp3")), played)
    }

    @Test
    fun cancelWhileSpeakingStopsPlaybackAndSkipsTheFollowUp() {
        startRun()
        controller.onEvent(VoiceEventType.INTENT_END, mapOf("conversation_id" to "c1", "continue_conversation" to "1"))
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/t.mp3"))
        assertEquals(State.RESPONDING, controller.currentState)
        val requestsBefore = requests().size
        assertTrue(controller.cancel())
        assertEquals(1, stops)
        assertEquals(State.IDLE, controller.currentState)
        assertTrue(sent.last().first == Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED && !sent.last().second.bool(1))
        // The stopped player reports done: ignored, no follow-up run.
        pendingDone!!(false)
        assertEquals(State.IDLE, controller.currentState)
        assertEquals(requestsBefore, requests().size)
        assertEquals(1, events.count { it == VoiceEvent.Idle })
    }

    /** A subscription as the server hands it out. [onSend] decides what a send does; by default it takes everything. */
    private class FakeSubscription(override val flags: Int = 12, private val client: String = "ha") : VoiceSubscription {
        override var active = true
        override var connected = true
        val audio = ArrayList<Int>()
        var onSend: () -> Boolean = { true }
        override fun sameClient(other: VoiceSubscription) = other is FakeSubscription && other.client == client
        var stops = 0
        override fun send(type: Int, payload: ProtoWriter): Boolean {
            if (!active || !onSend()) return false
            if (type == Msg.VOICE_ASSISTANT_REQUEST && !ProtoMessage(payload.toByteArray()).bool(1)) stops++
            if (type == Msg.VOICE_ASSISTANT_AUDIO && !ProtoMessage(payload.toByteArray()).bool(2)) audio += ProtoMessage(payload.toByteArray()).bytes(1)[0].toInt()
            return true
        }
    }

    private fun startCheckOn(subscription: FakeSubscription, controller: VoiceAssistantController = this.controller) {
        controller.onSubscribe(subscription, true)
        val match = WakeWordMatch(subscription, "okay_nabu", 1f, 0.97f, byteArrayOf(1, 0), byteArrayOf(2, 0))
        assertTrue(controller.onWakeWord("Okay Nabu", match))
    }

    /** #5323: the server swaps the subscription before it tells the controller, and a frame can arrive in between. */
    @Test
    fun aFrameRefusedJustBeforeTheSwitchGoesToTheNextSubscriptionInOrder() {
        val old = FakeSubscription()
        startCheckOn(old)
        controller.onMicAudio(byteArrayOf(3, 0))
        old.active = false
        controller.onMicAudio(byteArrayOf(4, 0))
        controller.onSubscribe(old, false)
        controller.onMicAudio(byteArrayOf(5, 0))
        val next = FakeSubscription(flags = 4)
        controller.onSubscribe(next, true)
        controller.onMicAudio(byteArrayOf(6, 0))
        assertEquals(listOf(1, 2, 3), old.audio)
        assertEquals(listOf(4, 5, 6), next.audio)
        assertEquals(0, controller.keptChunks)
    }

    /** Sending what was kept can find the queue full: the server closes the connection and says so within the call. */
    @Test
    fun aConnectionThatClosesWhileTheKeptSoundGoesOutStaysGone() {
        val old = FakeSubscription()
        startCheckOn(old)
        old.active = false
        controller.onSubscribe(old, false)
        controller.onMicAudio(byteArrayOf(3, 0))
        val next = FakeSubscription()
        next.onSend = {
            next.active = false
            next.connected = false
            controller.onSubscribe(next, false)
            false
        }
        controller.onSubscribe(next, true)
        assertFalse(controller.isSubscribed)
        assertEquals(State.IDLE, controller.currentState)
        assertEquals(0, controller.keptChunks)
        assertEquals("nothing was shown", emptyList<VoiceEvent>(), events)
    }

    /** Back after more than the second a change of flags may take: the old run and its sound are over, the client is welcome. */
    @Test
    fun aClientThatComesBackTooLateStartsAfresh() {
        val old = FakeSubscription()
        startCheckOn(old)
        old.active = false
        controller.onSubscribe(old, false)
        controller.onMicAudio(byteArrayOf(3, 0))
        now += 1_001
        val next = FakeSubscription()
        controller.onSubscribe(next, true)
        assertEquals("no sound from before", emptyList<Int>(), next.audio)
        assertEquals(State.IDLE, controller.currentState)
        assertEquals(0, controller.keptChunks)
        assertTrue(controller.isSubscribed)
        startCheckOn(next)
        assertTrue(controller.checking)
    }

    /** The limit is for the command. A check that takes longer than that must not end it before it began. */
    @Test
    fun theCommandLimitWaitsForTheVerdict() {
        val short = VoiceAssistantController(
            send = { _, _ -> true },
            player = object : UrlPlayer {
                override fun play(urls: List<String>, onDone: (Boolean) -> Unit) {}
                override fun stop() {}
            },
            wakeWords = object : WakeWordCatalog {
                override fun available() = emptyList<WakeWordInfo>()
                override fun activeIds() = emptyList<String>()
                override fun setActive(ids: List<String>) {}
            },
            emit = { events += it }, maxStreamMs = 3_000, clock = { now },
        )
        val ha = FakeSubscription()
        startCheckOn(ha, short)
        now += 4_000
        short.onMicAudio(byteArrayOf(3, 0))
        short.tick()
        assertTrue(short.checking)
        assertEquals("nothing is shown", emptyList<VoiceEvent>(), events)
        short.onEvent(ha, VoiceEventType.WAKE_WORD_END, emptyMap())
        now += 3_000
        short.tick()
        assertEquals(State.STREAMING, short.currentState)
        now += 1
        short.tick()
        assertEquals(State.AWAITING, short.currentState)
        assertEquals(listOf(VoiceEvent.Listening, VoiceEvent.Thinking), events)
    }

    /** The verdict is in the same moment as the deadline, and neither a frame nor a tick came first. */
    @Test
    fun anAcceptAfterTheDeadlineIsTooLate() {
        val ha = FakeSubscription()
        startCheckOn(ha)
        now += 6_000
        controller.onEvent(ha, VoiceEventType.WAKE_WORD_END, emptyMap())
        assertEquals(State.IDLE, controller.currentState)
        assertEquals("Home Assistant is told", 1, ha.stops)
        assertEquals(emptyList<VoiceEvent>(), events)
    }

    @Test
    fun anAcceptFromTheClientBeforeCannotAcceptForTheNextOne() =
        answerCrossesATakeover { old -> controller.onEvent(old, VoiceEventType.WAKE_WORD_END, emptyMap()) }

    @Test
    fun aRefusalFromTheClientBeforeCannotEndTheNextOnesRun() =
        answerCrossesATakeover { old -> controller.onStartResponse(old, 0, true) }

    /** [answer] of the old client waits for the controller's lock while another client takes over and starts a check. */
    private fun answerCrossesATakeover(answer: (VoiceSubscription) -> Unit) {
        val old = FakeSubscription()
        startCheckOn(old)
        val next = FakeSubscription(client = "another")
        val late = Thread { answer(old) }
        old.onSend = {
            // Under the controller's lock, as a send is.
            late.start()
            val until = System.currentTimeMillis() + 5_000
            while (late.state != Thread.State.BLOCKED && System.currentTimeMillis() < until) Thread.sleep(1)
            old.active = false
            startCheckOn(next)
            false
        }
        controller.onMicAudio(byteArrayOf(3, 0))
        late.join(5_000)
        assertFalse(late.isAlive)
        assertTrue("the next client's check still waits for its own answer", controller.checking)
        assertEquals(emptyList<VoiceEvent>(), events)
    }

    @Test
    fun cancelThenImmediateNewRunSurvivesOldRunEnd() {
        startRun()
        assertTrue(controller.cancel())
        val reqsBeforeNew = requests().size
        assertTrue(controller.onWakeWord("Hey Jarvis"))
        assertEquals(State.STARTING, controller.currentState)
        assertEquals("new request waits for old RUN_END", reqsBeforeNew, requests().size)
        // Late RUN_END of the cancelled run releases the queued run rather than killing it.
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        assertEquals("new request sent after old RUN_END", reqsBeforeNew + 1, requests().size)
        assertTrue(requests().last().bool(1))
        controller.onStartResponse(0, false)
        assertEquals(State.STREAMING, controller.currentState)
    }

    @Test
    fun pipelineErrorThenImmediateNewRunSurvivesOldRunEnd() {
        startRun()
        controller.onEvent(VoiceEventType.ERROR, mapOf("code" to "stt-no-text-recognized", "message" to "No text"))
        assertEquals(State.IDLE, controller.currentState)
        val reqsBeforeNew = requests().size
        assertTrue(controller.onWakeWord("Hey Jarvis"))
        assertEquals(State.STARTING, controller.currentState)
        assertEquals("new request waits for old RUN_END", reqsBeforeNew, requests().size)
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        assertEquals(reqsBeforeNew + 1, requests().size)
        assertTrue(requests().last().bool(1))
        controller.onStartResponse(0, false)
        assertEquals(State.STREAMING, controller.currentState)
    }

    @Test
    fun announcementWhileAwaitingIgnoresInFlightReplyAndKeepsStartConversation() {
        startRun()
        controller.onEvent(VoiceEventType.STT_VAD_END, emptyMap())
        assertEquals(State.AWAITING, controller.currentState)
        events.clear()

        controller.onAnnounce("http://ha/ann.mp3", "Front door", "", startConversation = true)
        assertEquals(State.ANNOUNCING, controller.currentState)
        val annDone = pendingDone!!

        // In-flight pipeline finishes after the announcement started: must not overwrite or replace it.
        controller.onEvent(VoiceEventType.TTS_START, mapOf("text" to "Stale reply"))
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/stale.mp3"))
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())

        assertEquals(State.ANNOUNCING, controller.currentState)
        assertEquals(listOf(listOf("http://ha/ann.mp3")), played)
        assertFalse(events.any { it is VoiceEvent.Reply && it.text == "Stale reply" })

        annDone(true)
        val finished = sent.filter { it.first == Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED }.map { it.second.bool(1) }
        assertEquals(listOf(true), finished)
        assertEquals("start_conversation still runs", State.STARTING, controller.currentState)
    }

    /** Home Assistant takes the next answer for the announcement it just sent, whatever was cut off for it: there's one, at the end. */
    @Test
    fun whatAnAnnouncementCutsOffSendsNoAnswerOfItsOwn() {
        fun answers() = sent.filter { it.first == Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED }.map { it.second.bool(1) }
        controller.onSubscribe(true)
        controller.onAnnounce("http://ha/a1.mp3", "First", "", startConversation = false)
        val firstDone = pendingDone!!
        controller.onAnnounce("http://ha/a2.mp3", "Second", "", startConversation = false)
        val secondDone = pendingDone!!
        firstDone(false) // the player says so late
        assertEquals("the second still plays", emptyList<Boolean>(), answers())
        secondDone(true)
        assertEquals(listOf(true), answers())
    }

    /** A streamed reply plays while its run still goes on. */
    @Test
    fun aStreamedReplyCancelledBeforeItsRunEndsLeavesTheNextRunAlone() {
        for (announced in listOf(false, true)) {
            startRun()
            controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/reply.mp3")) // its RUN_END is still to come
            if (announced) controller.onAnnounce("http://ha/door.mp3", "Door", "", startConversation = false)
            controller.cancel()
            assertTrue(controller.onWakeWord("Hey Jarvis"))
            controller.onEvent(VoiceEventType.RUN_END, emptyMap())
            assertEquals(State.STARTING, controller.currentState)
            controller.onStartResponse(0, false)
            assertEquals(State.STREAMING, controller.currentState)
            controller.cancel()
            controller.onEvent(VoiceEventType.RUN_END, emptyMap())
        }
    }

    /** The microphone fails: a run that listens ends without an event of its own, and what Home Assistant works on or the panel says goes on. */
    @Test
    fun aLostMicrophoneEndsOnlyARunThatListens() {
        startRun()
        events.clear()
        val stops = requests().count { !it.bool(1) }
        assertTrue(controller.onMicrophoneLost())
        assertEquals(State.IDLE, controller.currentState)
        assertEquals("Home Assistant hears of it", stops + 1, requests().count { !it.bool(1) })
        assertEquals("what's wrong comes from the engine", emptyList<VoiceEvent>(), events)
        controller.onEvent(VoiceEventType.RUN_END, emptyMap())

        startRun()
        controller.onEvent(VoiceEventType.STT_VAD_END, emptyMap())
        assertFalse(controller.onMicrophoneLost())
        assertEquals(State.AWAITING, controller.currentState)
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/reply.mp3"))
        assertFalse(controller.onMicrophoneLost())
        assertEquals(State.RESPONDING, controller.currentState)
    }

    /** aioesphomeapi resolves the awaited announce with the first FINISHED that comes after its request. */
    @Test
    fun anAnnouncementOverAReplyIsNotReportedFinishedBeforeItPlayed() {
        startRun()
        controller.onEvent(VoiceEventType.TTS_END, mapOf("url" to "http://ha/reply.mp3"))
        assertEquals(State.RESPONDING, controller.currentState)
        sent.clear()
        controller.onAnnounce("http://ha/doorbell.mp3", "Doorbell", "", startConversation = false)
        val done = pendingDone!!
        assertEquals("answers while the announcement plays", 0, sent.count { it.first == Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED })
        done(true)
        assertEquals(listOf(true), sent.filter { it.first == Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED }.map { it.second.bool(1) })
    }
}
