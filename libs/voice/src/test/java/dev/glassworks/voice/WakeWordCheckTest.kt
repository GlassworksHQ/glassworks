package dev.glassworks.voice

import android.app.Application
import dev.glassworks.esphome.Msg
import dev.glassworks.esphome.VoiceEventType
import dev.glassworks.esphome.VoiceSubscription
import dev.glassworks.voice.VoiceAssistantController.State
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Home Assistant's second check of a wake word (#5323), from the microphone frame to the bytes on the connection: the real
 * engine, controller and API server, with [HaClient] as Home Assistant. Every sample has its own number.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class WakeWordCheckTest {
    /** Hears the word when told, [at] samples into the frame. */
    private class Scripted : WakeDetector {
        @Volatile var at: Int? = null
        private var last = Int.MAX_VALUE
        override fun process(frame: ShortArray): Float {
            val hit = at
            at = null
            last = hit ?: frame.size
            return if (hit != null) 0.98f else 0f
        }
        override val scoredAt get() = last
        override fun close() = Unit
    }

    private val panel = VoicePanel()
    private val controller = panel.controller
    private val detector = Scripted()
    private var fed = 0
    private lateinit var engine: VoiceEngine
    private lateinit var ha: HaClient

    private fun start(word: String = "okay_nabu", flags: Int = 12, custom: CustomWords? = null) {
        val config = VoiceConfig(threshold = 0.97f, refractoryMs = 0, modelsDir = Files.createTempDirectory("models").toFile(), customWords = custom)
        engine = VoiceEngine(RuntimeEnvironment.getApplication(), config, word, onActiveWordChanged = {}, launchMicrophone = {}) { detector }
        engine.controller = controller
        engine.start(muted = false)
        engine.exec.submit {}.get(5, TimeUnit.SECONDS)
        ha = panel.connect()
        subscribe(flags)
    }

    private fun subscribe(flags: Int, client: HaClient = ha) { client.subscribe(flags); client.received() }

    @After fun stop() {
        if (::engine.isInitialized) engine.stop()
        if (::ha.isInitialized) ha.close()
        panel.close()
    }

    private fun numbered(from: Int, until: Int) = ShortArray(until - from) { ((from + it) % 30_000 + 1).toShort() }

    /** One 80 ms microphone frame; [wake]: the word is recognized after that many of its samples. */
    private fun frame(wake: Int? = null) {
        detector.at = wake
        engine.onMicFrame(numbered(fed, fed + 1280))
        fed += 1280
    }

    /** Twenty quiet frames, then the word 640 samples into the next. Returns what Home Assistant got. */
    private fun wake(): List<HaClient.Frame> {
        repeat(20) { frame() }
        frame(wake = 640)
        return ha.received()
    }

    private fun List<HaClient.Frame>.pcm() = filter { it.type == Msg.VOICE_ASSISTANT_AUDIO }.fold(ByteArray(0)) { all, f -> all + f.message.bytes(1) }
    private fun List<HaClient.Frame>.requests() = filter { it.type == Msg.VOICE_ASSISTANT_REQUEST }.map { it.message }
    private fun List<HaClient.Frame>.stops() = requests().count { !it.bool(1) }

    private fun assertNothingKept() = assertTrue("sound left in memory", engine.wakeAudio.samples?.all { it == 0.toShort() } ?: true)

    /** Nothing was shown, played or paused, and the panel waits for the next wake word. */
    private fun assertQuietAndIdle() {
        assertEquals(emptyList<VoiceEvent>(), panel.events.toList())
        assertEquals(State.IDLE, controller.currentState)
        assertFalse(controller.checking)
        assertNothingKept()
    }

    @Test fun theWakeWordGoesFirstThenTheCommandWithoutAGapOrARepeat() {
        start()
        val first = wake()
        val end = 20 * 1280 + 640
        val request = first.first().message
        assertEquals(Msg.VOICE_ASSISTANT_REQUEST, first.first().type)
        assertTrue(request.bool(1))
        assertEquals("Okay Nabu", request.string(5))
        assertEquals("okay_nabu", request.string(6))
        assertEquals("a second and a half", 48_000, request.uint32(7))
        assertEquals(0.98f, request.float(8))
        assertEquals(0.97f, request.float(9))
        assertEquals("one microphone", 0, request.uint32(10))
        assertNothingKept()
        assertTrue("before any answer", controller.checking)

        frame()
        val sent = first.pcm() + ha.received().pcm()
        assertArrayEquals(numbered(end - 24_000, fed).toPcm(), sent)
        assertArrayEquals("the announced bytes end with the word",
            numbered(end - 24_000, end).toPcm(), sent.copyOf(request.uint32(7)))

        // The answers that say nothing about the word change nothing.
        ha.startResponse()
        ha.event(VoiceEventType.RUN_START, "url" to "http://192.0.2.1/tts.mp3")
        ha.event(VoiceEventType.STT_START)
        ha.received()
        assertEquals(emptyList<VoiceEvent>(), panel.events.toList())

        ha.event(VoiceEventType.WAKE_WORD_END)
        ha.received()
        assertEquals("no WakeDetected, so no chime", listOf(VoiceEvent.Listening), panel.events.toList())
        val from = fed
        frame()
        assertArrayEquals(numbered(from, fed).toPcm(), ha.received().pcm())
        ha.event(VoiceEventType.STT_VAD_END)
        ha.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/tts.mp3")
        ha.received()
        assertEquals(State.RESPONDING, controller.currentState)
        panel.finishPlayback!!(true)
        assertEquals("the reply is reported as ever", listOf(Msg.VOICE_ASSISTANT_ANNOUNCE_FINISHED), ha.received().map { it.type })
    }

    @Test fun rightAfterTheStartItSendsOnlyWhatItHeard() {
        start()
        frame()
        frame(wake = 160)
        val sent = ha.received()
        assertEquals((1280 + 160) * 2, sent.first().message.uint32(7))
        assertArrayEquals(numbered(0, 2560).toPcm(), sent.pcm())
    }

    @Test fun aRejectedWordEndsWithoutATraceAndTheNextOneWorks() {
        start()
        wake()
        ha.event(VoiceEventType.WAKE_WORD_REJECTED)
        ha.event(VoiceEventType.RUN_END)
        assertEquals("Home Assistant ended it itself", 0, ha.received().requests().size)
        assertQuietAndIdle()
        // Whatever still comes from that run isn't spoken.
        ha.event(VoiceEventType.STT_END, "text" to "from the TV")
        ha.event(VoiceEventType.TTS_START, "text" to "Sorry")
        ha.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/late.mp3")
        ha.received()
        assertQuietAndIdle()
        assertEquals(emptyList<List<String>>(), panel.played.toList())
        val from = fed
        val again = wake()
        assertArrayEquals("only sound since the rejection", numbered(maxOf(from, fed - 640 - 24_000), fed).toPcm(), again.pcm())
    }

    @Test fun withoutAnAnswerItStopsAfterSixSecondsAndALateOneIsIgnored() {
        start()
        wake()
        panel.now += 5_999
        frame()
        controller.tick()
        assertTrue(controller.checking)
        assertEquals(0, ha.received().stops())
        panel.now += 1
        controller.tick()
        assertEquals(1, ha.received().stops())
        assertQuietAndIdle()
        ha.event(VoiceEventType.WAKE_WORD_END)
        ha.received()
        assertQuietAndIdle()

        // The microphone notices it too, without waiting for the tick.
        wake()
        panel.now += 6_000
        frame()
        assertEquals(1, ha.received().stops())
        assertEquals(State.IDLE, controller.currentState)
    }

    @Test fun anErrorOrARefusedRunBeforeTheVerdictIsQuiet() {
        start()
        wake()
        ha.startResponse()
        ha.event(VoiceEventType.RUN_START)
        ha.event(VoiceEventType.ERROR, "code" to "duplicate_wake_up_detected", "message" to "Another panel heard it")
        ha.received()
        assertQuietAndIdle()
        ha.event(VoiceEventType.RUN_END)
        wake()
        ha.startResponse(error = true)
        ha.received()
        assertQuietAndIdle()
    }

    @Test fun aLostConnectionEndsTheCheckAndTheNextClientGetsNoneOfIt() {
        start()
        wake()
        val mid = fed
        ha.close()
        val until = System.currentTimeMillis() + 5_000
        while (controller.checking) { assertTrue(System.currentTimeMillis() < until); Thread.sleep(5) }
        assertQuietAndIdle()
        frame()
        ha = panel.connect()
        subscribe(12)
        assertEquals(emptyList<HaClient.Frame>(), ha.received())
        frame(wake = 1280)
        assertArrayEquals(numbered(mid + 1280, fed).toPcm(), ha.received().pcm())
    }

    @Test fun ofTwoConnectionsOnlyTheOneThatAskedHearsAndDecides() {
        start()
        wake()
        panel.connect().use { other ->
            subscribe(12, other)
            assertQuietAndIdle()
            frame()
            assertEquals("the check ended with its client", 0, other.received().size + ha.received().size)
            val from = fed
            frame(wake = 1280)
            assertEquals(0, ha.received().size)
            assertArrayEquals("only what was heard for it", numbered(from - 1280, fed).toPcm(), other.received().pcm())
            ha.event(VoiceEventType.WAKE_WORD_END)
            ha.received()
            assertEquals("the first client can't accept it", emptyList<VoiceEvent>(), panel.events.toList())
            other.event(VoiceEventType.WAKE_WORD_END)
            other.received()
            assertEquals(listOf(VoiceEvent.Listening), panel.events.toList())
        }
    }

    @Test fun switchedOnAndOffWhileConnectedItFollows() {
        start(flags = 4)
        repeat(3) { frame() }
        assertNull("not asked: nothing kept, nothing allocated", engine.wakeAudio.samples)

        ha.unsubscribe(); subscribe(12) // as Home Assistant switches: off the old way, on the new
        val on = fed
        frame(wake = 1280)
        val checked = ha.received()
        assertEquals("okay_nabu", checked.requests().single().string(6))
        assertArrayEquals("nothing from before it was asked", numbered(on, fed).toPcm(), checked.pcm())

        ha.event(VoiceEventType.WAKE_WORD_REJECTED)
        ha.event(VoiceEventType.RUN_END) // always follows
        ha.unsubscribe(); subscribe(4)
        assertQuietAndIdle()
        frame()
        assertNull(engine.wakeAudio.samples)
        frame(wake = 640)
        val plain = ha.received().single().message
        assertEquals("Okay Nabu", plain.string(5))
        assertEquals("", plain.string(6))
        assertEquals(0, plain.uint32(7))
        assertEquals(listOf(VoiceEvent.WakeDetected), panel.events.toList())
    }

    /**
     * The checker stopped answering: Home Assistant 2026.12.4 switches the flag off first, then accepts, and the run goes
     * on (seen on a real one, with Voice Support paused).
     */
    @Test fun switchedOffInTheMiddleOfACheckTheWordStillCounts() {
        start()
        wake()
        val from = fed
        ha.unsubscribe()
        ha.received()
        frame() // falls between the two messages
        assertEquals("kept, not sent", 0, ha.received().size)
        ha.subscribe(4)
        val kept = ha.received().pcm()
        assertArrayEquals("the frame in between", numbered(from, fed).toPcm(), kept)
        frame()
        assertArrayEquals("nothing lost, nothing twice", numbered(from, fed).toPcm(), kept + ha.received().pcm())
        assertEquals(emptyList<VoiceEvent>(), panel.events.toList())
        ha.event(VoiceEventType.WAKE_WORD_END)
        ha.received()
        assertEquals(listOf(VoiceEvent.Listening), panel.events.toList())
        val command = fed
        ha.unsubscribe() // and back on during the command
        ha.received()
        frame()
        ha.subscribe(12)
        val between = ha.received().pcm()
        frame()
        assertArrayEquals(numbered(command, fed).toPcm(), between + ha.received().pcm())
        assertEquals(State.STREAMING, controller.currentState)
    }

    @Test fun aCommandWithoutACheckSurvivesTheSwitchToo() {
        start(flags = 4)
        frame(wake = 640)
        ha.received()
        val from = fed
        frame()
        ha.unsubscribe()
        ha.received()
        frame()
        ha.subscribe(12)
        assertEquals("not before the answer", 0, ha.received().size)
        ha.startResponse()
        val waited = ha.received().pcm()
        ha.unsubscribe()
        ha.received()
        frame()
        ha.subscribe(4)
        val between = ha.received().pcm()
        frame()
        assertArrayEquals(numbered(from, fed).toPcm(), waited + between + ha.received().pcm())
        assertEquals(listOf(VoiceEvent.WakeDetected, VoiceEvent.Listening), panel.events.toList())
    }

    @Test fun ifItDoesNotSubscribeAgainTheRunEnds() {
        start()
        wake()
        ha.unsubscribe()
        ha.received()
        panel.now += 999
        controller.tick()
        assertTrue(controller.checking)
        panel.now += 1
        controller.tick()
        assertQuietAndIdle()
    }

    /** Sound that waits for the new subscription goes with the run, however that ends. */
    @Test fun soundKeptDuringTheSwitchGoesWhenTheRunEnds() {
        start()
        fun gap() {
            wake()
            ha.unsubscribe()
            ha.received()
            frame()
            assertEquals(1, controller.keptChunks)
        }
        gap()
        engine.setMuted(true)
        assertEquals("muted", 0, controller.keptChunks)
        assertQuietAndIdle()
        engine.setMuted(false)
        subscribe(12)
        gap()
        panel.now += 1_000
        controller.tick()
        assertEquals("not subscribed again", 0, controller.keptChunks)
        assertQuietAndIdle()
        subscribe(12)
        gap()
        controller.cancel()
        assertEquals("cancelled", 0, controller.keptChunks)
    }

    @Test fun mutingEndsACheckAndOverwritesTheSound() {
        start()
        repeat(5) { frame() }
        val memory = engine.wakeAudio.samples!!
        assertTrue(memory.any { it != 0.toShort() })
        engine.setMuted(true)
        assertTrue("overwritten, not only forgotten", memory.all { it == 0.toShort() })
        frame() // one that was on its way
        assertTrue(memory.all { it == 0.toShort() })
        engine.setMuted(false)
        wake()
        engine.setMuted(true)
        assertEquals(1, ha.received().stops())
        assertQuietAndIdle()
        ha.event(VoiceEventType.WAKE_WORD_END)
        ha.received()
        assertQuietAndIdle()
    }

    /** Somebody rings while a word nobody said is being checked: the intercom gets the microphone, or it declines the call. */
    @Test fun aCallDuringACheckGetsTheMicrophone() {
        start()
        wake()
        assertTrue(controller.checking)
        assertTrue("the call was declined", controller.lendMicrophone())
        assertEquals("Home Assistant hears that it's over", 1, ha.received().stops())
        assertQuietAndIdle()
        ha.event(VoiceEventType.WAKE_WORD_END) // the answer that was on its way
        ha.received()
        assertQuietAndIdle()
        controller.returnMicrophone()
        assertEquals("okay_nabu", wake().requests().single().string(6))
    }

    @Test fun aGapInTheMicrophoneAndTheEndOverwriteTheSoundToo() {
        start()
        frame()
        val memory = engine.wakeAudio.samples!!
        engine.micReadFailed(-3)
        assertTrue(memory.all { it == 0.toShort() })
        frame()
        assertTrue(memory.any { it != 0.toShort() })
        engine.stop()
        assertTrue(memory.all { it == 0.toShort() })
        assertNull(engine.wakeAudio.samples)
    }

    /** Even if Home Assistant asks, one of these goes the way it always did. */
    /** It goes by the name in Home Assistant's select, which picks the assistant by it (#5422). */
    @Test fun aLegacyWordSkipsTheCheck() = skipsTheCheck("Computer (openWakeWord)") { start(word = "computer_v0.1") }

    /** Also one whose phrase is an official word's, which Home Assistant would ask for by its name. */
    @Test fun aCustomWordSkipsTheCheck() = skipsTheCheck("Hey Jarvis") {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("custom", 0)
        val word = CustomWord("http://192.0.2.1/hey_jarvis.json", MicroModel("custom_hey_jarvis", "Hey Jarvis", "0".repeat(64), 0.9f, 5))
        prefs.edit().putString(CustomWords.KEY, word.toJson()).commit()
        val words = CustomWords(Files.createTempDirectory("custom").toFile(), prefs)
        assertTrue(WakeWords.parse(word.model.id, words.word) is WakeWord.Custom)
        start(word = word.model.id, custom = words)
    }

    private fun skipsTheCheck(phrase: String, start: () -> Unit) {
        start()
        repeat(3) { frame() }
        assertNull(engine.wakeAudio.samples)
        frame(wake = 640)
        val sent = ha.received().single()
        // The whole message: no fields 6 to 9.
        val said = "2a%02x".format(phrase.length) + phrase.toByteArray().joinToString("") { "%02x".format(it) }
        assertEquals("90:0801180122051d0000803f$said", sent.toString())
        assertEquals(listOf(VoiceEvent.WakeDetected), panel.events.toList())
    }

    @Test fun aTapAFollowUpAndAnAnnouncementAreWhatTheyWere() {
        start()
        frame()
        assertTrue(controller.startListening())
        assertEquals("90:080118012205" + "1d0000803f", ha.received().single().toString())
        assertEquals(listOf(VoiceEvent.Listening), panel.events.toList())
        ha.startResponse()
        ha.event(VoiceEventType.INTENT_END, "conversation_id" to "abc", "continue_conversation" to "1")
        ha.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/a.mp3")
        ha.received()
        panel.finishPlayback!!(true)
        assertEquals("the follow-up has no wake word", listOf("120:0801", "90:08011203616263180122051d0000803f"), ha.received().map { "$it" })
        controller.cancel()
        ha.received()

        // An announcement in the middle of a check: the check goes, the announcement plays.
        wake()
        panel.events.clear()
        ha.send(Msg.VOICE_ASSISTANT_ANNOUNCE_REQUEST, dev.glassworks.esphome.ProtoWriter().string(1, "http://192.0.2.1/dinner.mp3").string(2, "Dinner"))
        assertEquals(1, ha.received().stops())
        assertEquals(State.ANNOUNCING, controller.currentState)
        panel.finishPlayback!!(true)
        assertEquals("120:0801", ha.received().single().toString())
    }

    // A person's tap takes the place of a check. Home Assistant's events don't name their run, so the old one's come late here.

    /** Home Assistant takes a run on: 2026.12.4 answers the request first, dev starts the run first ([startsFirst]). */
    private fun taken(startsFirst: Boolean, url: String) {
        if (!startsFirst) ha.startResponse()
        ha.event(VoiceEventType.RUN_START, "url" to url)
        if (startsFirst) ha.startResponse()
    }

    /** A check that Home Assistant has taken on, as it does within milliseconds. */
    private fun checkTaken(startsFirst: Boolean = false) {
        start()
        wake()
        taken(startsFirst, "http://192.0.2.1/old.mp3")
        ha.received()
        assertTrue(controller.checking)
    }

    /** What can still come of the stopped run, in Home Assistant's order: its RUN_END is always last (assist_pipeline/run.py). */
    private val lateEvents: Map<String, List<Pair<Int, Array<Pair<String, String>>>>> = mapOf(
        "its end alone" to emptyList(),
        "an error" to listOf(VoiceEventType.ERROR to arrayOf("code" to "stt-stream-failed", "message" to "old")),
        "accepted" to listOf(
            VoiceEventType.WAKE_WORD_END to emptyArray(), VoiceEventType.STT_START to emptyArray(),
            VoiceEventType.STT_VAD_END to emptyArray(), VoiceEventType.STT_END to arrayOf("text" to "old"),
        ),
        "rejected" to listOf(VoiceEventType.WAKE_WORD_REJECTED to emptyArray()),
    )

    /**
     * The new run from its request to its end, as if there had never been another. Listening comes twice, at the tap and with
     * the answer, as for every tap. [answered]: the answer came already.
     */
    private fun assertTheTapsRunWorks(why: String, answered: Boolean = false, startsFirst: Boolean = false) {
        if (answered) ha.event(VoiceEventType.RUN_START) else taken(startsFirst, "http://192.0.2.1/new.mp3")
        ha.event(VoiceEventType.STT_START)
        ha.received()
        assertEquals(why, listOf(VoiceEvent.Listening, VoiceEvent.Listening), panel.events.toList())
        assertEquals(why, State.STREAMING, controller.currentState)
        ha.event(VoiceEventType.STT_END, "text" to "new")
        ha.event(VoiceEventType.RUN_END)
        ha.received()
        assertEquals(why, listOf(VoiceEvent.Listening, VoiceEvent.Listening, VoiceEvent.Heard("new"), VoiceEvent.Thinking, VoiceEvent.Idle), panel.events.toList())
        assertEquals(why, State.IDLE, controller.currentState)
    }

    @Test fun aTapDuringACheckListensAtOnceAndLosesNothing() {
        checkTaken()
        val tapped = fed
        assertTrue(controller.startListening())
        assertEquals("the sign comes before any answer", listOf(VoiceEvent.Listening), panel.events.toList())
        assertFalse(controller.checking)
        frame(); frame()
        assertEquals("only the stop, until the old run has ended", listOf(false), ha.received().map { it.message.bool(1) })
        ha.event(VoiceEventType.RUN_END)
        val request = ha.received().single()
        assertEquals("a request without a wake word", "90:0801180122051d0000803f", request.toString())
        frame()
        ha.startResponse()
        assertArrayEquals("everything since the tap", numbered(tapped, fed).toPcm(), ha.received().pcm())
        assertTheTapsRunWorks("", answered = true)
    }

    @Test fun lateEventsBeforeTheOldRunsEndDoNothingToTheTapsRun() {
        for ((what, events) in lateEvents) {
            checkTaken()
            assertTrue(controller.startListening())
            for ((type, data) in events) ha.event(type, *data)
            assertEquals(what, 1, ha.received().size)
            assertEquals(what, listOf(VoiceEvent.Listening), panel.events.toList())
            ha.event(VoiceEventType.RUN_END)
            assertTrue(what, ha.received().requests().single().bool(1))
            assertTheTapsRunWorks(what)
            endOfRound()
        }
    }

    /** Home Assistant is slow: the new run is on its way when the old one's events come, before and after the answer to its request. */
    @Test fun lateEventsAfterTheWaitDoNothingToTheTapsRunEither() {
        for ((what, events) in lateEvents) for (answered in listOf(false, true)) {
            checkTaken()
            assertTrue(controller.startListening())
            ha.received()
            panel.now += 999
            frame()
            assertEquals(what, emptyList<HaClient.Frame>(), ha.received())
            panel.now += 1
            frame()
            assertTrue(what, ha.received().requests().single().bool(1))
            if (answered) ha.startResponse()
            for ((type, data) in events) ha.event(type, *data)
            ha.event(VoiceEventType.RUN_END)
            assertEquals("$what: nothing more goes out", 0, ha.received().requests().size)
            assertEquals(what, if (answered) State.STREAMING else State.STARTING, controller.currentState)
            assertTheTapsRunWorks("$what, answered: $answered", answered)
            endOfRound()
        }
    }

    /** Home Assistant's dev keeps the old run's end to itself once the next request is there. The first RUN_END is the new run's then. */
    @Test fun anOldEndThatNeverComesTakesNothingFromTheTapsRun() {
        checkTaken(startsFirst = true)
        assertTrue(controller.startListening())
        ha.received()
        panel.now += 1_000
        controller.tick() // no microphone frame just then
        assertTrue(ha.received().requests().single().bool(1))
        assertTheTapsRunWorks("", startsFirst = true)
    }

    /** The old run's own end is under way as someone taps: its verdict or error came, its RUN_END not yet. */
    @Test fun aTapRightAfterTheVerdictOrAnErrorWaitsForTheEndToo() {
        for (last in listOf("rejected", "an error")) {
            checkTaken()
            val (type, data) = lateEvents.getValue(last).single()
            ha.event(type, *data)
            ha.received()
            assertQuietAndIdle()
            assertTrue(controller.startListening())
            assertEquals(last, 0, ha.received().size)
            ha.event(VoiceEventType.RUN_END)
            assertTrue(last, ha.received().requests().single().bool(1))
            assertTheTapsRunWorks(last)
            endOfRound()
        }
    }

    /** A check that a short call stopped, a second one that Home Assistant took on right after it, and a tap that stopped that. */
    private fun tapAfterTwoChecks(startsFirst: Boolean = false) {
        checkTaken(startsFirst)
        assertTrue(controller.lendMicrophone())
        controller.returnMicrophone()
        wake()
        ha.startResponse()
        assertTrue("the second check", controller.checking)
        assertTrue(controller.startListening())
        ha.received()
        assertEquals(listOf(VoiceEvent.Listening), panel.events.toList())
    }

    /** 2026.12.4: the second check waited for the first to close, and starts then although it was stopped. */
    @Test fun afterTwoStoppedChecksTheTapWaitsForBothEnds() {
        for ((what, events) in lateEvents) {
            tapAfterTwoChecks()
            for ((type, data) in events) ha.event(type, *data)
            ha.event(VoiceEventType.RUN_END)
            assertEquals("$what: the first one's end is not the second one's", 0, ha.received().size)
            ha.event(VoiceEventType.RUN_START, "url" to "http://192.0.2.1/old.mp3")
            for ((type, data) in events) ha.event(type, *data)
            assertEquals(what, 0, ha.received().size)
            ha.event(VoiceEventType.RUN_END)
            assertTrue(what, ha.received().requests().single().bool(1))
            assertTheTapsRunWorks(what)
            endOfRound()
        }
    }

    /** As above, and the second check's end takes longer than the tap waits. */
    @Test fun theSecondStoppedChecksLateEndDoesNothingToTheTapsRun() {
        for (answered in listOf(false, true)) {
            tapAfterTwoChecks()
            ha.event(VoiceEventType.RUN_END)
            ha.event(VoiceEventType.RUN_START)
            ha.received()
            panel.now += 1_000
            frame()
            assertTrue(ha.received().requests().single().bool(1))
            if (answered) ha.startResponse()
            ha.event(VoiceEventType.ERROR, "code" to "stt-no-text-recognized", "message" to "old")
            ha.event(VoiceEventType.RUN_END)
            assertTheTapsRunWorks("answered: $answered", answered)
            endOfRound()
        }
    }

    /** dev says nothing more about either. 2026.12.4 may end the first and never start the second. */
    @Test fun afterTwoStoppedChecksMissingEndsTakeNothingFromTheTapsRun() {
        for (firstEnds in listOf(false, true)) {
            tapAfterTwoChecks(startsFirst = !firstEnds)
            if (firstEnds) ha.event(VoiceEventType.RUN_END)
            panel.now += 999
            controller.tick()
            assertEquals(0, ha.received().requests().size)
            panel.now += 1
            controller.tick()
            assertTrue(ha.received().requests().single().bool(1))
            assertTheTapsRunWorks("first ends: $firstEnds", startsFirst = !firstEnds)
            endOfRound()
        }
    }

    /** The first check's end comes, or doesn't, while the second is checked: the second one's verdict counts. */
    @Test fun aSecondCheckRightAfterAStoppedOneGetsItsVerdict() {
        for (firstEnds in listOf(false, true)) {
            checkTaken(startsFirst = !firstEnds)
            assertTrue(controller.lendMicrophone())
            controller.returnMicrophone()
            wake()
            ha.startResponse()
            if (firstEnds) ha.event(VoiceEventType.RUN_END)
            ha.received()
            assertTrue("still checking", controller.checking)
            ha.event(VoiceEventType.RUN_START)
            ha.event(VoiceEventType.WAKE_WORD_END)
            ha.received()
            assertEquals(listOf(VoiceEvent.Listening), panel.events.toList())
            ha.event(VoiceEventType.STT_END, "text" to "new")
            ha.event(VoiceEventType.RUN_END)
            ha.received()
            assertEquals(listOf(VoiceEvent.Listening, VoiceEvent.Heard("new"), VoiceEvent.Thinking, VoiceEvent.Idle), panel.events.toList())
            endOfRound()
        }
    }

    /** Home Assistant was busy for more than a second: the old request's answer comes after the tap's request. */
    @Test fun aLateAnswerToTheCheckIsNotTheTapsAnswer() {
        for (error in listOf(false, true)) {
            start()
            wake()
            assertTrue(controller.startListening())
            ha.received()
            panel.now += 1_000
            controller.tick()
            assertTrue(ha.received().requests().single().bool(1))
            ha.startResponse(error)
            frame()
            assertEquals("nothing goes out before Home Assistant has taken the tap's request", 0, ha.received().size)
            assertEquals(State.STARTING, controller.currentState)
            assertEquals(listOf(VoiceEvent.Listening), panel.events.toList())
            if (!error) {
                ha.event(VoiceEventType.RUN_START)
                ha.event(VoiceEventType.RUN_END)
            }
            assertTheTapsRunWorks("error: $error")
            endOfRound()
        }
    }

    /** Likewise with a second wake word instead of a tap. */
    @Test fun aLateErrorAnswerToAStoppedCheckLeavesTheNextOneAlone() {
        start()
        wake()
        assertTrue(controller.lendMicrophone())
        controller.returnMicrophone()
        wake()
        ha.startResponse(error = true)
        ha.received()
        assertTrue("still checking", controller.checking)
        taken(startsFirst = false, "http://192.0.2.1/new.mp3")
        ha.event(VoiceEventType.WAKE_WORD_END)
        ha.received()
        assertEquals(listOf(VoiceEvent.Listening), panel.events.toList())
    }

    /** 2026.12.4 answers before the run starts: an answered check can still start when the tap's request is out. */
    @Test fun anAnsweredChecksLateStartIsNotTheTapsStart() {
        start()
        anAnsweredCheckStartsLate()
    }

    private fun anAnsweredCheckStartsLate() {
        wake()
        ha.startResponse()
        ha.received()
        assertTrue(controller.startListening())
        panel.now += 1_000
        controller.tick()
        assertTrue(ha.received().requests().last().bool(1))
        ha.event(VoiceEventType.RUN_START)
        ha.event(VoiceEventType.STT_END, "text" to "old")
        ha.event(VoiceEventType.RUN_END)
        ha.received()
        assertEquals(State.STARTING, controller.currentState)
        assertTheTapsRunWorks("")
    }

    /** Nothing was sent for that tap yet, and nothing may be once the microphone is muted. */
    @Test fun mutingEndsATapThatStillWaits() {
        checkTaken()
        assertTrue(controller.startListening())
        frame()
        ha.received()
        engine.setMuted(true)
        assertEquals(listOf(VoiceEvent.Listening, VoiceEvent.Idle), panel.events.toList())
        assertEquals(State.IDLE, controller.currentState)
        assertEquals("sound left in memory", 0, controller.keptChunks)
        ha.event(VoiceEventType.RUN_END)
        panel.now += 1_000
        controller.tick()
        assertEquals(emptyList<HaClient.Frame>(), ha.received())
        endOfRound()

        // Home Assistant was asked, but has none of the sound: it doesn't get any, and the next tap is a run of its own.
        for (answered in listOf(false, true)) {
            checkTaken()
            assertTrue(controller.startListening())
            ha.event(VoiceEventType.RUN_END)
            ha.received()
            if (answered) ha.startResponse() else frame()
            assertEquals(0, ha.received().size)
            engine.setMuted(true)
            assertEquals("answered: $answered", listOf(false), ha.received().map { it.message.bool(1) })
            assertEquals(VoiceEvent.Idle, panel.events.last())
            assertEquals(State.IDLE, controller.currentState)
            assertEquals(0, controller.keptChunks)
            if (!answered) ha.startResponse()
            assertEquals("nothing after mute", 0, ha.received().size)
            engine.setMuted(false)
            panel.events.clear()
            assertTrue(controller.startListening())
            ha.event(VoiceEventType.RUN_START)
            ha.event(VoiceEventType.RUN_END)
            assertTrue(ha.received().requests().single().bool(1))
            assertTheTapsRunWorks("answered: $answered")
            endOfRound()
        }
    }

    /** What was sent before stays sent, and the run goes on. What waits for a new subscription is thrown away. */
    @Test fun mutingThrowsAwayWhatACommandHasNotSentYet() {
        start(flags = 4)
        frame()
        assertTrue(controller.startListening())
        ha.startResponse()
        ha.received()
        frame()
        assertEquals(1, ha.received().size)
        ha.unsubscribe()
        ha.received()
        frame()
        assertEquals(1, controller.keptChunks)
        engine.setMuted(true)
        assertEquals(0, controller.keptChunks)
        frame() // one that was on its way
        assertEquals(0, controller.keptChunks)
        ha.subscribe(12)
        assertEquals("nothing after mute", 0, ha.received().size)
        assertEquals(State.STREAMING, controller.currentState)
    }

    /** Home Assistant is changing its flags: the stop and the request go out as soon as it has subscribed again. */
    @Test fun aTapBetweenTwoSubscriptionsStopsTheCheckToo() {
        checkTaken()
        ha.unsubscribe()
        ha.received()
        assertTrue(controller.startListening())
        assertEquals(listOf(VoiceEvent.Listening), panel.events.toList())
        assertEquals(0, ha.received().size)
        ha.subscribe(4)
        assertEquals("the check's stop", listOf(false), ha.received().map { it.message.bool(1) })
        ha.event(VoiceEventType.RUN_END)
        assertTrue(ha.received().requests().single().bool(1))
        assertTheTapsRunWorks("")
        endOfRound()

        checkTaken()
        ha.unsubscribe()
        ha.received()
        assertTrue(controller.startListening())
        panel.now += 1_000
        controller.tick()
        assertEquals("it didn't come back", listOf(VoiceEvent.Listening, VoiceEvent.Idle), panel.events.toList())
        assertEquals(State.IDLE, controller.currentState)
    }

    /** The same for a call or mute, which start no run of their own. */
    @Test fun aCallBetweenTwoSubscriptionsStopsTheCheckToo() {
        checkTaken()
        ha.unsubscribe()
        ha.received()
        assertTrue(controller.lendMicrophone())
        ha.subscribe(12)
        assertEquals(listOf(false), ha.received().map { it.message.bool(1) })
        assertQuietAndIdle()
    }

    /** Somebody ends the check in that gap in another way: Home Assistant hears it with the next subscription. */
    @Test fun aCancelledCheckBetweenTwoSubscriptionsIsStoppedToo() {
        val dinner = dev.glassworks.esphome.ProtoWriter().string(1, "http://192.0.2.1/dinner.mp3")
        for (accepted in listOf(false, true)) {
            stopsInTheGap("cancel, accepted: $accepted", accepted) { controller.cancel() }
            endOfRound()
            stopsInTheGap("announcement, accepted: $accepted", accepted) { ha.send(Msg.VOICE_ASSISTANT_ANNOUNCE_REQUEST, dinner) }
            controller.cancel()
            endOfRound()
        }
        stopsInTheGap("close", accepted = false) { controller.close() } // last: it takes no run again
    }

    private fun stopsInTheGap(why: String, accepted: Boolean, end: () -> Unit) {
        checkTaken()
        if (accepted) ha.event(VoiceEventType.WAKE_WORD_END)
        ha.unsubscribe()
        ha.received()
        end()
        assertEquals(why, 0, ha.received().size)
        ha.subscribe(12)
        assertEquals(why, listOf(false), ha.received().map { it.message.bool(1) })
        ha.unsubscribe(); ha.subscribe(4)
        assertEquals("$why: once", 0, ha.received().size)
    }

    /** 2026.12.4 may still start a check that an announcement stopped. Nothing of it plays over the announcement. */
    @Test fun aCheckThatAnAnnouncementStoppedStaysSilent() {
        start()
        wake()
        ha.startResponse()
        ha.send(Msg.VOICE_ASSISTANT_ANNOUNCE_REQUEST, dev.glassworks.esphome.ProtoWriter().string(1, "http://192.0.2.1/dinner.mp3"))
        ha.event(VoiceEventType.RUN_START, "url" to "http://192.0.2.1/old.mp3")
        ha.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/old.mp3")
        ha.event(VoiceEventType.RUN_END)
        ha.received()
        assertEquals(listOf(listOf("http://192.0.2.1/dinner.mp3")), panel.played.toList())
        assertEquals(State.ANNOUNCING, controller.currentState)
    }

    /** The same for a run that listens already: an accepted check or a tap. The next run is its own again. */
    @Test fun aRunThatAnAnnouncementStoppedStaysSilent() {
        for (tap in listOf(false, true)) {
            val why = "tap: $tap"
            if (tap) {
                start()
                assertTrue(controller.startListening())
                taken(startsFirst = false, "http://192.0.2.1/old.mp3")
            } else {
                checkTaken()
                ha.event(VoiceEventType.WAKE_WORD_END)
            }
            ha.received()
            assertEquals(why, State.STREAMING, controller.currentState)
            panel.events.clear()
            announce(startConversation = false)
            assertEquals(why, 1, ha.received().stops())
            ha.event(VoiceEventType.STT_END, "text" to "old")
            ha.event(VoiceEventType.TTS_START, "text" to "old")
            ha.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/old.mp3")
            ha.event(VoiceEventType.RUN_END)
            ha.received()
            assertEquals(why, listOf(listOf("http://192.0.2.1/dinner.mp3")), panel.played.toList())
            assertEquals(why, listOf(VoiceEvent.Reply("Dinner", announcement = true), VoiceEvent.Speaking), panel.events.toList())
            assertEquals(why, State.ANNOUNCING, controller.currentState)
            panel.finishPlayback!!(true)
            panel.events.clear()
            assertTrue(why, controller.startListening())
            assertTrue(why, ha.received().requests().single().bool(1))
            assertTheTapsRunWorks(why)
            panel.played.clear()
            endOfRound()
        }
    }

    private fun announce(startConversation: Boolean) = ha.send(
        Msg.VOICE_ASSISTANT_ANNOUNCE_REQUEST,
        dev.glassworks.esphome.ProtoWriter().string(1, "http://192.0.2.1/dinner.mp3").string(2, "Dinner").bool(4, startConversation),
    )

    /** A reply or an announcement that asks for more: with the microphone muted there is nobody to listen to. */
    @Test fun aMutedMicrophoneStartsNoFollowUp() {
        for (announcement in listOf(false, true)) {
            val why = "announcement: $announcement"
            start()
            if (announcement) announce(startConversation = true) else {
                assertTrue(controller.startListening())
                taken(startsFirst = false, "http://192.0.2.1/a.mp3")
                ha.event(VoiceEventType.INTENT_END, "conversation_id" to "abc", "continue_conversation" to "1")
                ha.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/a.mp3")
                ha.event(VoiceEventType.RUN_END)
            }
            ha.received()
            engine.setMuted(true)
            panel.events.clear()
            panel.finishPlayback!!(true)
            assertEquals(why, listOf("120:0801"), ha.received().map { "$it" })
            assertEquals(why, listOf<VoiceEvent>(VoiceEvent.Idle), panel.events.toList())
            assertEquals(why, State.IDLE, controller.currentState)
            endOfRound()
        }
    }

    // What Home Assistant sends between two subscriptions is lost, answers too, so from there on they can't be counted.

    /** The check's answer is lost in the gap, or comes right after it. Either way the next one is the tap's. */
    @Test fun afterAGapTheNextAnswerIsStillTheTapsOwn() {
        for (late in listOf(false, true)) for (tapFirst in listOf(false, true)) {
            val why = "late: $late, tap before the gap: $tapFirst"
            start()
            wake()
            if (tapFirst) assertTrue(controller.startListening())
            ha.unsubscribe()
            ha.received()
            if (!late) ha.startResponse()
            if (!tapFirst) assertTrue(controller.startListening())
            subscribe(12)
            if (late) ha.startResponse()
            panel.now += 999
            controller.tick()
            assertEquals("$why: something old may still answer", 0, ha.received().requests().size)
            panel.now += 1
            controller.tick()
            assertTrue(why, ha.received().requests().single().bool(1))
            assertTheTapsRunWorks(why)
            endOfRound()
        }
    }

    /** The tap's request was out as well: nobody can tell whose answer comes, so it is stopped and goes out anew. */
    @Test fun aTapAskedForBeforeTheGapIsAskedForAgain() {
        for (answers in 0..2) for (startsFirst in listOf(false, true)) {
            val why = "$answers answers, starts first: $startsFirst"
            start()
            wake()
            assertTrue(controller.startListening())
            panel.now += 1_000
            frame()
            assertTrue(ha.received().requests().last().bool(1))
            ha.unsubscribe()
            ha.received()
            ha.subscribe(12)
            assertEquals("$why: the stop", listOf(false), ha.received().map { it.message.bool(1) })
            repeat(answers) { ha.startResponse() }
            assertEquals("$why: the sound stays", 0, ha.received().size)
            assertEquals(why, 1, controller.keptChunks)
            panel.now += 1_000
            controller.tick()
            assertTrue(why, ha.received().requests().single().bool(1))
            assertTheTapsRunWorks(why, startsFirst = startsFirst)
            endOfRound()
        }
    }

    /** Nothing old is left to answer then: the tap's request stays the one it was. */
    @Test fun aTapWhoseCheckWasAnsweredKeepsItsRequestOverTheGap() {
        checkTaken()
        assertTrue(controller.startListening())
        ha.event(VoiceEventType.RUN_END)
        assertTrue(ha.received().requests().last().bool(1))
        ha.unsubscribe()
        ha.received()
        ha.subscribe(12)
        assertEquals(0, ha.received().size)
        assertTheTapsRunWorks("")
    }

    /** The check was answered long before the gap and starts right after it, when the tap's request is out: still its start. */
    @Test fun anAnsweredChecksStartAfterTheGapIsNotTheTapsStart() {
        start()
        wake()
        ha.startResponse()
        ha.received()
        assertTrue(controller.startListening())
        panel.now += 1_000
        controller.tick()
        assertTrue(ha.received().requests().last().bool(1))
        ha.unsubscribe()
        ha.received()
        subscribe(12)
        ha.event(VoiceEventType.RUN_START)
        ha.event(VoiceEventType.STT_END, "text" to "old")
        ha.event(VoiceEventType.RUN_END)
        ha.received()
        assertEquals(State.STARTING, controller.currentState)
        assertTheTapsRunWorks("")
    }

    /** A RUN_START without its answer, because that was lost, doesn't make this Home Assistant one that starts first. */
    @Test fun aLostAnswerTeachesNothingAboutTheOrder() {
        start()
        wake()
        ha.unsubscribe()
        ha.received()
        ha.startResponse() // lost
        subscribe(12)
        ha.event(VoiceEventType.RUN_START)
        ha.event(VoiceEventType.WAKE_WORD_REJECTED)
        ha.event(VoiceEventType.RUN_END)
        ha.received()
        assertQuietAndIdle()
        anAnsweredCheckStartsLate()
    }

    /** Learned from one connection, and that client left between runs: it says nothing about the next one. */
    @Test fun whatOneConnectionTaughtIsForgottenWithTheNext() {
        checkTaken(startsFirst = true)
        ha.event(VoiceEventType.WAKE_WORD_REJECTED)
        ha.event(VoiceEventType.RUN_END)
        ha.received()
        assertQuietAndIdle()
        ha.unsubscribe()
        ha.received()
        ha.close()
        ha = panel.connect()
        subscribe(12)
        anAnsweredCheckStartsLate()
    }

    /** The connection refused the request: Home Assistant knows nothing of it, so there is nothing to wait for. */
    @Test fun aCheckThatNeverWentOutHoldsNothingUp() {
        val sent = ArrayList<Boolean>()
        val c = VoiceAssistantController(
            send = { _, p -> sent += dev.glassworks.esphome.ProtoMessage(p.toByteArray()).bool(1); true },
            player = object : UrlPlayer {
                override fun play(urls: List<String>, onDone: (Boolean) -> Unit) = Unit
                override fun stop() = Unit
            },
            wakeWords = object : WakeWordCatalog {
                override fun available() = emptyList<dev.glassworks.esphome.WakeWordInfo>()
                override fun activeIds() = emptyList<String>()
                override fun setActive(ids: List<String>) = Unit
            },
            emit = {}, clock = { 0L },
        )
        val refuses = object : VoiceSubscription {
            override val flags = 12
            override val active = true
            override val connected = true
            override fun sameClient(other: VoiceSubscription) = other === this
            override fun send(type: Int, payload: dev.glassworks.esphome.ProtoWriter) = false
        }
        c.onSubscribe(refuses, true)
        assertFalse(c.onWakeWord("Okay Nabu", WakeWordMatch(refuses, "okay_nabu", 0.98f, 0.97f, ByteArray(2_560), ByteArray(0))))
        assertTrue(c.startListening())
        assertEquals(listOf(true), sent)
    }

    @Test fun twoTapsAreOneRun() {
        checkTaken()
        assertTrue(controller.startListening())
        assertFalse(controller.startListening())
        assertEquals(1, ha.received().stops())
        ha.event(VoiceEventType.RUN_END)
        assertFalse(controller.startListening())
        assertTrue(ha.received().requests().single().bool(1))
        assertTheTapsRunWorks("")
    }

    /** Whichever comes first has the microphone. */
    @Test fun aTapAndACallAtTheSameMoment() {
        checkTaken()
        assertTrue(controller.startListening())
        assertFalse("someone is about to talk", controller.lendMicrophone())
        ha.event(VoiceEventType.RUN_END)
        ha.received()
        assertTheTapsRunWorks("")
        endOfRound()

        checkTaken()
        assertTrue(controller.lendMicrophone())
        assertFalse("the call has the microphone", controller.startListening())
        assertEquals("only the check's stop", listOf(false), ha.received().requests().map { it.bool(1) })
        assertQuietAndIdle()
        controller.returnMicrophone()
        assertTrue("a call that was over at once", controller.startListening())
        assertEquals(0, ha.received().size)
        ha.event(VoiceEventType.RUN_END)
        assertTrue(ha.received().requests().single().bool(1))
        assertTheTapsRunWorks("")
    }

    @Test fun aRunCancelledWhileItWaitsIsNeverAskedFor() {
        checkTaken()
        assertTrue(controller.startListening())
        ha.received()
        assertTrue(controller.cancel())
        ha.event(VoiceEventType.RUN_END)
        panel.now += 1_000
        controller.tick()
        assertEquals(emptyList<HaClient.Frame>(), ha.received())
        assertEquals(listOf(VoiceEvent.Listening, VoiceEvent.Idle), panel.events.toList())
        assertEquals(State.IDLE, controller.currentState)
    }

    /** The preview is switched off meanwhile: the request goes once Home Assistant has subscribed again. */
    @Test fun aRunThatWaitsSurvivesTheSwitchAndEndsWithItsClient() {
        checkTaken()
        assertTrue(controller.startListening())
        ha.unsubscribe()
        ha.received()
        panel.now += 500
        ha.event(VoiceEventType.RUN_END)
        subscribe(4)
        panel.now += 500
        frame()
        assertTrue(ha.received().requests().single().bool(1))
        assertTheTapsRunWorks("")
        endOfRound()

        checkTaken()
        assertTrue(controller.startListening())
        val before = ha
        ha = panel.connect()
        subscribe(12)
        assertEquals("the one it was for is gone", listOf(VoiceEvent.Listening, VoiceEvent.Idle), panel.events.toList())
        before.close()
        panel.events.clear()
        assertTrue("nobody's end to wait for", controller.startListening())
        assertTrue(ha.received().requests().single().bool(1))
        assertTheTapsRunWorks("")
    }

    /** Ready for another [start]. */
    private fun endOfRound() {
        engine.stop()
        ha.close()
        panel.events.clear()
        fed = 0
    }

    /** #5333: a wake word that dismisses a finished timer is nobody else's business, and the next one is checked. */
    @Test fun aWordTheAppUsedSendsNothing() {
        start()
        var ringing = true
        controller.wakeWordTaken = { ringing.also { ringing = false } }
        assertEquals("not a byte", emptyList<HaClient.Frame>(), wake())
        assertQuietAndIdle()
        frame()
        assertEquals(emptyList<HaClient.Frame>(), ha.received())
        assertEquals("okay_nabu", wake().requests().single().string(6))
        assertTrue(controller.checking)
    }

    /** #5501: a second request after a flag change waits past 2 s; the opening speech stays intact in preroll. */
    @Test fun aSecondRequestAfterAFlagChangeKeepsTheStartOfTheCommand() {
        start()
        wake()
        val tapped = fed
        assertTrue(controller.startListening())
        // 1 s wait for the stopped check (12 frames = 960 ms), then first tap request goes out at 1,040 ms.
        repeat(12) { panel.now += 80; frame() }
        panel.now += 80
        frame()
        assertTrue("first tap request sent", ha.received().requests().last().bool(1))
        // Flag change stops the first tap request and queues a second wait of END_WAIT_MS (1 s).
        ha.unsubscribe()
        ha.received()
        panel.now += 80
        frame()
        ha.subscribe(12)
        assertEquals("the stop", listOf(false), ha.received().map { it.message.bool(1) })
        // 13 more frames (1,040 ms) across the second wait + 2 frames (160 ms) before HA answers = 29 frames (2.32 s).
        repeat(13) { panel.now += 80; frame() }
        assertTrue("second tap request sent", ha.received().requests().single().bool(1))
        repeat(2) { panel.now += 80; frame() }
        ha.startResponse()
        val sent = ha.received().pcm()
        assertArrayEquals("every sample from the tap onward arrives without cutting the start", numbered(tapped, fed).toPcm(), sent)
        assertTheTapsRunWorks("second request after flag change", answered = true)
    }

    /** #5501: a refused check after a flag change ends at once when no older run still awaits an answer. */
    @Test fun aRefusedCheckAfterAFlagChangeEndsAtOnceWhenNoOlderRunAwaitsAnAnswer() {
        start()
        wake()
        ha.unsubscribe()
        ha.received()
        subscribe(12)
        ha.startResponse(error = true)
        ha.received()
        assertQuietAndIdle()

        // Also when an older stopped check is still in `ending`, if it was already answered before the gap,
        // the refusal after the gap can only be the new check's.
        endOfRound()
        start()
        wake()
        ha.startResponse()
        engine.setMuted(true)
        ha.received()
        engine.setMuted(false)
        wake()
        ha.unsubscribe()
        ha.received()
        subscribe(12)
        ha.startResponse(error = true)
        ha.received()
        assertQuietAndIdle()
    }

    /** #5501: when an unanswered older run crossed the same flag change, an error response may be its own and does not kill the new check. */
    @Test fun anOlderUnansweredRunsRefusalAfterAFlagChangeDoesNotEndTheNewCheck() {
        start()
        wake()
        // Mute stops the first (unanswered) check and leaves it in `ending` with !answered.
        engine.setMuted(true)
        ha.received()
        engine.setMuted(false)
        wake()
        ha.unsubscribe()
        ha.received()
        subscribe(12)
        // This error could be the stopped check's own refusal, so the new check stays alive.
        ha.startResponse(error = true)
        ha.received()
        assertTrue("new check stays alive", controller.checking)
        ha.event(VoiceEventType.RUN_START)
        ha.event(VoiceEventType.WAKE_WORD_END)
        ha.received()
        assertEquals(listOf(VoiceEvent.Listening), panel.events.toList())
        assertEquals(State.STREAMING, controller.currentState)
    }

    /** The command's time limit starts when it is accepted, not with the check. */
    @Test fun anAcceptedCommandHasItsWholeTime() {
        start()
        wake()
        panel.now += 2_500
        ha.event(VoiceEventType.WAKE_WORD_END)
        ha.received()
        panel.now += 15_000
        controller.tick()
        assertEquals(State.STREAMING, controller.currentState)
        panel.now += 1
        controller.tick()
        assertEquals("106:1001", ha.received().single().toString())
    }

    /** The client left between the frame and the request: the word isn't lost, its audio isn't sent. */
    @Test fun audioForAClientThatLeftGoesNowhere() {
        start()
        val gone = object : VoiceSubscription {
            override val flags = 12
            override val active = false
            override val connected = false
            override fun sameClient(other: VoiceSubscription) = false
            override fun send(type: Int, payload: dev.glassworks.esphome.ProtoWriter) = error("sent to nobody")
        }
        assertTrue(controller.onWakeWord("Okay Nabu", WakeWordMatch(gone, "okay_nabu", 1f, 0.97f, ByteArray(2), ByteArray(2))))
        val request = ha.received().single().message
        assertEquals("", request.string(6))
        assertEquals(State.STARTING, controller.currentState)
    }

    /** #5323: a number for what it costs. Not a limit, except that nobody pays for it unasked. */
    @Test fun whatKeepingTheSoundCosts() {
        start(flags = 4)
        fun perFrameNs(): Long {
            val f = ShortArray(1280)
            repeat(20_000) { engine.onMicFrame(f) }
            val t = System.nanoTime()
            repeat(20_000) { engine.onMicFrame(f) }
            return (System.nanoTime() - t) / 20_000
        }
        val off = perFrameNs()
        ha.unsubscribe(); subscribe(12)
        val on = perFrameNs()
        println("wake word audio: ${engine.wakeAudio.samples!!.size * 2} bytes kept, $off ns a frame without, $on ns with (a frame is 80 ms)")
        assertEquals(48_000, engine.wakeAudio.samples!!.size * 2)
    }
}
