package dev.glassworks.voice

import android.app.Application
import dev.glassworks.esphome.Msg
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.VoiceEventType
import dev.glassworks.voice.VoiceAssistantController.State
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Two wake words, each with its own assistant (#5422): the real engine, controller and API server, and Home Assistant's two
 * selects on the other end of the connection.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TwoWakeWordsTest {
    /** Hears its word when told, with that score, [at] samples into the frame. */
    private class Scripted(val id: String) : WakeDetector {
        @Volatile var next: Pair<Float, Int>? = null
        @Volatile var closed = false
        private var last = Int.MAX_VALUE
        override fun process(frame: ShortArray): Float {
            val hit = next
            next = null
            last = hit?.second ?: frame.size
            return hit?.first ?: 0f
        }
        override val scoredAt get() = last
        override fun close() { closed = true }
    }

    /**
     * Home Assistant's side as 2026.12.4 has it: esphome/select.py async_satellite_config_updated and async_select_option,
     * entry_data.py async_assist_satellite_set_wake_word, and the loop in assist_satellite.py handle_pipeline_start.
     * tools/voice/ha_two_wake_words.py runs the same steps on the real source. [selects]: 1 is what it had before the second.
     */
    private class HomeAssistant(val client: HaClient, private val selects: Int = 2, val options: MutableList<String> = MutableList(selects) { NONE }) {
        private var words = emptyMap<String, String>()
        private val shared = LinkedHashMap<Int, String>()
        var max = 0
            private set
        var active = emptyList<String>()
            private set

        /** On each connect, and after each pick. */
        fun read() = apply {
            client.send(Msg.VOICE_ASSISTANT_CONFIGURATION_REQUEST)
            val cfg = client.received().single { it.type == Msg.VOICE_ASSISTANT_CONFIGURATION_RESPONSE }.message
            words = cfg.messages(1).associate { it.string(2) to it.string(1) }
            active = cfg.strings(2)
            max = cfg.uint32(3)
            for (i in 0 until selects) {
                var option = options[i]
                if (i == 0 && active.size == 1 && option == NONE) option = words.entries.firstOrNull { it.value == active[0] }?.key ?: NONE
                if (words[option] !in active) option = NONE
                options[i] = option
                words[option]?.let { shared[i] = it } ?: shared.remove(i)
            }
        }

        fun pick(select: Int, option: String) {
            options[select - 1] = option
            words[option]?.let { shared[select - 1] = it } ?: shared.remove(select - 1)
            set(*shared.values.toTypedArray())
            read()
        }

        fun set(vararg ids: String) = client.send(Msg.VOICE_ASSISTANT_SET_CONFIGURATION, ProtoWriter().strings(1, ids.toList()))

        /** Which assistant answers a request with this phrase: the first select that has it, else the first. */
        fun assistant(phrase: String): Int = options.indexOf(phrase).coerceAtLeast(0) + 1

        companion object { const val NONE = "no_wake_word" }
    }

    private val none = HomeAssistant.NONE
    private val dir = Files.createTempDirectory("models").toFile()
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("two-${System.nanoTime()}", 0)
    private val customWords = CustomWords(File(dir, "custom"), prefs)
    private val detectors = ConcurrentHashMap<String, Scripted>()
    private val loads = CopyOnWriteArrayList<String>()
    private val stored = CopyOnWriteArrayList<List<String>>()
    @Volatile private var failing: String? = null
    private lateinit var engine: VoiceEngine
    private lateinit var panel: VoicePanel
    private lateinit var ha: HomeAssistant

    private fun start(first: String = "okay_nabu", second: String = "", max: Int = 2, selects: Int = 2, flags: Int = 4, threshold: Float = 0.97f) {
        val config = VoiceConfig(threshold = threshold, refractoryMs = 0, modelsDir = dir, customWords = customWords, maxActiveWords = max)
        engine = VoiceEngine(RuntimeEnvironment.getApplication(), config, listOf(first, second), { stored += it }, retryDelay = { 50L }, launchMicrophone = {}) { word ->
            loads += word.id
            if (word.id == failing) throw ModelsMissingException("no ${word.id}", ModelFailure.Offline)
            Scripted(word.id).also { detectors[word.id] = it }
        }
        panel = VoicePanel(engine)
        engine.controller = panel.controller
        engine.start(muted = false)
        connect(flags, selects)
    }

    private fun connect(flags: Int = 4, selects: Int = 2, options: MutableList<String> = MutableList(selects) { none }) {
        ha = HomeAssistant(panel.connect(), selects, options)
        ha.client.subscribe(flags)
        ha.read()
        settled()
    }

    /** Home Assistant connects again and remembers what its selects showed. */
    private fun reconnect() {
        ha.client.close()
        connect(options = ha.options)
    }

    private fun settled() { engine.exec.submit {}.get(5, TimeUnit.SECONDS) }
    private fun pick(select: Int, option: String) { ha.pick(select, option); settled() }

    @After fun stop() {
        // Not every test has an engine.
        if (::engine.isInitialized) engine.stop()
        if (::ha.isInitialized) ha.client.close()
        if (::panel.isInitialized) panel.close()
    }

    /** The words are said in one frame, each with its score; returns the requests Home Assistant gets. */
    private fun say(vararg said: Pair<String, Float>, at: Int = 1280): List<HaClient.Frame> {
        for ((id, score) in said) detectors.getValue(id).next = score to at
        engine.onMicFrame(ShortArray(1280))
        return ha.client.received()
    }

    private fun List<HaClient.Frame>.request() = single { it.type == Msg.VOICE_ASSISTANT_REQUEST }.message

    /** Says [id] and gives the assistant that answers; the run is over after it. */
    private fun assistantFor(id: String): Int {
        val phrase = say(id to 0.99f).request().string(5)
        panel.controller.cancel()
        ha.client.received()
        return ha.assistant(phrase)
    }

    // ---- which assistant

    @Test fun eachWordHasTheAssistantOfItsSelect() {
        start()
        assertEquals("Home Assistant may pick two", 2, ha.max)
        assertEquals("the word the panel had", listOf("Okay Nabu", none), ha.options)
        pick(2, "Hey Jarvis")
        assertEquals(listOf(listOf("okay_nabu", "hey_jarvis")), stored.toList())
        assertEquals(listOf("Okay Nabu", "Hey Jarvis"), ha.options)
        assertEquals(1, assistantFor("okay_nabu"))
        assertEquals(2, assistantFor("hey_jarvis"))
        reconnect()
        assertEquals("a reconnect changes nothing", listOf("Okay Nabu", "Hey Jarvis"), ha.options)
        assertEquals(2, assistantFor("hey_jarvis"))
        assertEquals(1, stored.size)
    }

    @Test fun aFollowUpQuestionStaysWithTheAssistantThatAsked() {
        start(second = "hey_jarvis")
        ha.options[1] = "Hey Jarvis"
        fun ask(url: String) {
            ha.client.startResponse()
            ha.client.event(VoiceEventType.INTENT_END, "conversation_id" to "abc", "continue_conversation" to "1")
            ha.client.event(VoiceEventType.TTS_END, "url" to url)
            ha.client.received()
            panel.finishPlayback!!(true)
        }
        assertEquals("Hey Jarvis", say("hey_jarvis" to 0.99f).request().string(5))
        repeat(2) { n ->
            panel.events.clear()
            ask("http://192.0.2.1/$n.mp3")
            val again = ha.client.received().request().string(5)
            assertEquals("question ${n + 1}", 2, ha.assistant(again))
            assertFalse("it isn't a wake word: no chime", VoiceEvent.WakeDetected in panel.events.toList())
        }
        panel.controller.cancel()
        ha.client.received()
        // A tap has no word, so neither has its follow-up: the first assistant, also right after the second one's.
        panel.controller.startListening()
        assertEquals("", ha.client.received().request().string(5))
        ask("http://192.0.2.1/tap.mp3")
        assertEquals("", ha.client.received().request().string(5))
    }

    @Test fun withOneWordAFollowUpNamesNone() {
        start()
        say("okay_nabu" to 0.99f)
        ha.client.startResponse()
        ha.client.event(VoiceEventType.INTENT_END, "conversation_id" to "abc", "continue_conversation" to "1")
        ha.client.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/a.mp3")
        ha.client.received()
        panel.finishPlayback!!(true)
        assertEquals("the same bytes as before two words", listOf("120:0801", "90:08011203616263180122051d0000803f"), ha.client.received().map { "$it" })
    }

    @Test fun withOnlyTheSecondSelectSetTheWordKeepsTheSecondAssistant() {
        start(second = "hey_jarvis")
        ha.options[1] = "Hey Jarvis"
        ha.options[0] = "Okay Nabu"
        ha.read()
        pick(1, none)
        assertEquals(listOf("", "hey_jarvis"), stored.last())
        assertTrue("the first model is let go", detectors.getValue("okay_nabu").closed)
        repeat(2) {
            reconnect()
            assertEquals("the first select doesn't take it", listOf(none, "Hey Jarvis"), ha.options)
            assertEquals(2, assistantFor("hey_jarvis"))
        }
        // Another word there stays the second one's, and the first select can be set again.
        pick(2, "Alexa")
        assertEquals(listOf("", "alexa"), stored.last())
        pick(1, "Okay Nabu")
        assertEquals(listOf("okay_nabu", "alexa"), stored.last())
        assertEquals(listOf("Okay Nabu", "Alexa"), ha.options)
        pick(2, none)
        pick(1, none)
        assertEquals(listOf("", ""), stored.last())
        assertEquals(emptyList<String>(), ha.active)
    }

    @Test fun theSameWordInBothIsOneModelAndTheFirstAssistant() {
        start()
        pick(2, "Okay Nabu")
        assertEquals("nothing to change", emptyList<List<String>>(), stored.toList())
        assertEquals(listOf("okay_nabu"), loads.toList())
        assertEquals(1, assistantFor("okay_nabu"))
        pick(2, "Hey Jarvis")
        pick(1, "Hey Jarvis")
        assertEquals("the second's word is the first's now", listOf("hey_jarvis", ""), stored.last())
        assertEquals("and its model moved with it", listOf("okay_nabu", "hey_jarvis"), loads.toList())
        assertFalse(detectors.getValue("hey_jarvis").closed)
        assertEquals(1, assistantFor("hey_jarvis"))
    }

    // ---- other kinds of word

    private val custom = CustomWord("https://example.org/w.json", MicroModel("custom_hey_computer", "Hey Computer", "ab".repeat(32), 0.6f, 5))

    @Test fun aCustomWordCanBeEitherWithItsOwnThreshold() {
        prefs.edit().putString(CustomWords.KEY, custom.toJson()).commit()
        start()
        pick(2, "Hey Computer")
        assertEquals("below its manifest's cutoff", emptyList<HaClient.Frame>(), say("custom_hey_computer" to 0.59f))
        assertEquals("Hey Computer", say("custom_hey_computer" to 0.61f).request().string(5))
        panel.controller.cancel()
        ha.client.received()
        assertEquals("the first word keeps the person's", emptyList<HaClient.Frame>(), say("okay_nabu" to 0.96f))
        assertEquals(2, assistantFor("custom_hey_computer"))
        pick(1, "Hey Computer")
        pick(2, "Okay Nabu")
        assertEquals(1, assistantFor("custom_hey_computer"))
        assertEquals(2, assistantFor("okay_nabu"))
    }

    @Test fun anOpenWakeWordFileCanBeTheSecond() {
        File(dir, "hey_mycroft_v0.1.tflite").writeText("x")
        start()
        pick(2, "Hey Mycroft (openWakeWord)")
        assertEquals(listOf("okay_nabu", "hey_mycroft_v0.1"), stored.last())
        assertEquals("openWakeWord's 0.5", "Hey Mycroft", say("hey_mycroft_v0.1" to 0.5f).request().string(5))
    }

    // ---- loading

    @Test fun theSecondModelIsLoadedOnlyWhilePicked() {
        start()
        assertEquals(listOf("okay_nabu"), loads.toList())
        assertEquals(VoiceReadiness.Ready, engine.readiness)
        pick(2, "Hey Jarvis")
        assertEquals(listOf("okay_nabu", "hey_jarvis"), loads.toList())
        pick(2, none)
        assertTrue(detectors.getValue("hey_jarvis").closed)
        assertFalse(detectors.getValue("okay_nabu").closed)
        assertEquals(listOf("okay_nabu", ""), stored.last())
        assertEquals(1, assistantFor("okay_nabu"))
    }

    @Test fun aSecondWordThatCannotLoadLeavesTheFirstListening() {
        start()
        failing = "hey_jarvis"
        pick(2, "Hey Jarvis")
        assertEquals(ModelFailure.Offline, (engine.readiness as VoiceReadiness.ModelFailed).failure)
        assertEquals(1, assistantFor("okay_nabu"))
        failing = null
        val until = System.currentTimeMillis() + 5_000
        while (engine.readiness != VoiceReadiness.Ready) { assertTrue("it tries again", System.currentTimeMillis() < until); Thread.sleep(10) }
        assertEquals(2, assistantFor("hey_jarvis"))
    }

    // ---- hearing

    @Test fun bothInTheSameMomentIsOneRunForTheHigherScore() {
        start(second = "hey_jarvis")
        assertEquals("Hey Jarvis", say("okay_nabu" to 0.975f, "hey_jarvis" to 0.99f).request().string(5))
        assertEquals("the other says it a frame later: a run is on", 0, say("okay_nabu" to 0.99f).count { it.type == Msg.VOICE_ASSISTANT_REQUEST })
        panel.controller.cancel()
        ha.client.received()
        assertEquals("a tie is the first's", "Okay Nabu", say("okay_nabu" to 0.98f, "hey_jarvis" to 0.98f).request().string(5))
    }

    @Test fun eitherWordDismissesATimer() {
        start(second = "hey_jarvis")
        for (id in listOf("okay_nabu", "hey_jarvis")) {
            var ringing = true
            panel.controller.wakeWordTaken = { ringing.also { ringing = false } }
            assertEquals(id, emptyList<HaClient.Frame>(), say(id to 0.99f))
            assertFalse(ringing)
        }
        assertEquals(State.IDLE, panel.controller.currentState)
    }

    @Test fun homeAssistantsCheckGetsTheWordThatWasHeard() {
        start(second = "hey_jarvis", flags = 12)
        engine.onMicFrame(ShortArray(1280) { 7 })
        val sent = say("hey_jarvis" to 0.98f, at = 640)
        val request = sent.request()
        assertEquals("hey_jarvis" to "Hey Jarvis", request.string(6) to request.string(5))
        assertEquals("both frames, up to the word", (1280 + 640) * 2, request.uint32(7))
        assertEquals("the second's own cutoff", 0.97f, request.float(9))
        assertTrue(panel.controller.checking)
        assertEquals(emptyList<VoiceEvent>(), panel.events.toList())
    }

    @Test fun aWordThatCannotBeCheckedIsNeverSentToTheCheck() {
        // Home Assistant doesn't ask then (_wake_word_audio_wanted), but its answer to a new word comes a moment late.
        prefs.edit().putString(CustomWords.KEY, custom.toJson()).commit()
        start(second = "custom_hey_computer", flags = 12)
        engine.onMicFrame(ShortArray(1280) { 7 })
        val sent = say("custom_hey_computer" to 0.98f)
        assertEquals("" to 0, sent.request().let { it.string(6) to it.uint32(7) })
        assertEquals("no sound from before the word", 1, sent.size)
        assertTrue(engine.wakeAudio.samples!!.all { it == 0.toShort() })
        assertEquals(listOf(VoiceEvent.WakeDetected), panel.events.toList())
    }

    // ---- everything else is as it was

    /** A Home Assistant with one select sends one id or none, and gets what it always got. */
    @Test fun anOlderHomeAssistantSeesTheSamePanel() {
        start(first = "hey_jarvis", selects = 1)
        assertEquals(listOf("hey_jarvis"), ha.active)
        assertEquals(listOf("Hey Jarvis"), ha.options)
        for ((option, id) in listOf("Alexa" to "alexa", none to "", "Okay Nabu" to "okay_nabu")) {
            pick(1, option)
            assertEquals(listOf(id, ""), stored.last())
            assertEquals(listOfNotNull(id.ifEmpty { null }), ha.active)
            assertEquals(option, ha.options[0])
        }
        ha.set("not_a_word")
        ha.read()
        assertEquals("an unknown one is ignored", listOf("okay_nabu"), ha.active)
        assertEquals(1, assistantFor("okay_nabu"))
    }

    @Test fun aPanelThatListensForOneRefusesTheSecond() {
        start(max = 1)
        assertEquals(1, ha.max)
        pick(2, "Hey Jarvis")
        assertEquals("the select goes back", listOf("Okay Nabu", none), ha.options)
        assertEquals(emptyList<List<String>>(), stored.toList())
        assertEquals(listOf("okay_nabu"), loads.toList())
        pick(1, "Alexa")
        assertEquals(listOf("alexa"), ha.active)
    }

    @Test fun homeAssistantsListIsPutBackInItsPlaces() {
        fun place(first: String, second: String, vararg ids: String) = placeWakeWords(listOf(first, second), ids.toList(), 2)
        // It sends its selects' picks in the order they were made, not the selects'.
        assertEquals(listOf("a", "b"), place("a", "b", "b", "a"))
        assertEquals(listOf("c", "b"), place("a", "b", "b", "c"))
        assertEquals(listOf("a", "c"), place("a", "b", "c", "a"))
        assertEquals(listOf("a", "b"), place("a", "", "b", "a"))
        assertEquals(listOf("a", "b"), place("", "b", "b", "a"))
        assertEquals(listOf("c", "d"), place("a", "b", "c", "d"))
        assertEquals(listOf("c", ""), place("a", "b", "c"))
        assertEquals(listOf("a", ""), place("", "", "a"))
        assertEquals(listOf("a", ""), place("a", "b", "a", "a"))
        assertEquals(listOf("b", ""), place("a", "b", "b", "b"))
        assertEquals(listOf("", ""), place("a", "b"))
        assertEquals(listOf("a"), placeWakeWords(listOf("a"), listOf("b", "a"), 1))
        assertEquals(listOf("b"), placeWakeWords(listOf("a"), listOf("b"), 1))
    }

    // ---- one front end

    @Test fun twoModelsOnSharedFeaturesHearWhatTheyWouldAlone() {
        val tensors = MicroTensors(stride = 3, inputScale = 0.10196078568696976f, inputZeroPoint = -128, outputScale = 0.00390625f, outputZeroPoint = 0)
        val clip = MwwFixtures.clip.copyOf(16_000)
        fun detector(window: Int, inputs: ArrayList<ByteArray>) = MicroDetector(tensors, window) { inputs += it.copyOf(); it.sumOf { b -> b.toInt() } and 0xFF }
        val windows = listOf(5, 7)
        val alone = windows.map { ArrayList<ByteArray>() }
        val shared = windows.map { ArrayList<ByteArray>() }
        val own = windows.mapIndexed { i, w -> detector(w, alone[i]) }
        val both = windows.mapIndexed { i, w -> detector(w, shared[i]) }
        val features = MicroFeatures()
        for (t in 0 until clip.size / 1280) {
            val frame = clip.copyOfRange(t * 1280, (t + 1) * 1280)
            features.accept(frame)
            for (i in windows.indices) {
                assertEquals(own[i].accept(frame), both[i].accept(features), 0f)
                assertEquals(own[i].scoredAt, both[i].scoredAt)
            }
        }
        for (i in windows.indices) {
            assertTrue(alone[i].isNotEmpty())
            assertEquals(alone[i].size, shared[i].size)
            for (k in alone[i].indices) assertArrayEquals(alone[i][k], shared[i][k])
        }
    }

    @Test fun theEngineComputesTheFeaturesOnceForBoth() {
        val seen = CopyOnWriteArrayList<Pair<MicroFeatures, List<IntArray>>>()
        val config = VoiceConfig(refractoryMs = 0, modelsDir = dir, maxActiveWords = 2)
        engine = VoiceEngine(RuntimeEnvironment.getApplication(), config, listOf("okay_nabu", "hey_jarvis"), {}, launchMicrophone = {}) {
            object : WakeDetector {
                override val usesFeatures get() = true
                override fun process(frame: ShortArray): Float = error("it has the features")
                override fun process(frame: ShortArray, features: MicroFeatures): Float { seen += features to features.rows.toList(); return 0f }
                override fun close() = Unit
            }
        }
        panel = VoicePanel(engine)
        engine.start(muted = false)
        connect()
        repeat(2) { n ->
            seen.clear()
            engine.onMicFrame(ShortArray(1280) { ((n * 1280 + it) % 300 * 40).toShort() })
            assertEquals("one frame, two models", 2, seen.size)
            assertTrue("the same features", seen[0].first === seen[1].first)
            assertTrue(seen[0].second.isNotEmpty() && seen[0].second.indices.all { seen[0].second[it] === seen[1].second[it] })
        }
        assertNotNull(seen)
        assertNull(engine.controller)
    }
}
