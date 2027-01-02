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
     * docs/research/two-wake-words.md has what the real functions did with the same steps. [selects]: 1 is what it had before the second.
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

    private fun start(first: String = "okay_nabu", second: String = "", max: Int = 2, selects: Int = 2, flags: Int = 4, threshold: Float = 0.97f, options: MutableList<String> = MutableList(selects) { none }) {
        val config = VoiceConfig(threshold = threshold, refractoryMs = 0, modelsDir = dir, customWords = customWords, maxActiveWords = max)
        engine = VoiceEngine(RuntimeEnvironment.getApplication(), config, listOf(first, second), { stored += it }, retryDelay = { 50L }, launchMicrophone = {}) { word ->
            loads += word.id
            if (word.id == failing) throw ModelsMissingException("no ${word.id}", ModelFailure.Offline)
            Scripted(word.id).also { detectors[word.id] = it }
        }
        panel = VoicePanel(engine)
        engine.controller = panel.controller
        engine.start(muted = false)
        connect(flags, selects, options)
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
        ha.client.event(VoiceEventType.RUN_END)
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
        ha.client.event(VoiceEventType.RUN_END)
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
        assertEquals("two stored words may be the other way round", listOf("hey_jarvis", "hey_jarvis"), stored.last())
        assertTrue("the first model is let go", detectors.getValue("okay_nabu").closed)
        repeat(2) {
            reconnect()
            assertEquals("the first select doesn't take it", listOf(none, "Hey Jarvis"), ha.options)
            assertEquals(2, assistantFor("hey_jarvis"))
        }
        // Another word there stays the second one's, and the first select can be set again.
        pick(2, "Alexa")
        assertEquals(listOf("alexa", "alexa"), stored.last())
        assertEquals(listOf(none, "Alexa"), ha.options)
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
        assertEquals(listOf(listOf("okay_nabu", "okay_nabu")), stored.toList())
        assertEquals("nothing to load", listOf("okay_nabu"), loads.toList())
        assertEquals(1, assistantFor("okay_nabu"))
        pick(2, "Hey Jarvis")
        pick(1, "Hey Jarvis")
        assertEquals("the second's word is the first's now", listOf("hey_jarvis", "hey_jarvis"), stored.last())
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
        ha.client.event(VoiceEventType.RUN_END)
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
        assertEquals("openWakeWord's 0.5, and the name as the select has it", "Hey Mycroft (openWakeWord)", say("hey_mycroft_v0.1" to 0.5f).request().string(5))
        panel.controller.cancel()
        ha.client.received()
        ha.client.event(VoiceEventType.RUN_END)
        assertEquals(2, assistantFor("hey_mycroft_v0.1"))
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
        ha.client.event(VoiceEventType.RUN_END)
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

    /** Up to 2025.9 (esphome/select.py): one select without a "no wake word", which shows the first active one. It sends one id. */
    @Test fun anOlderHomeAssistantSeesTheSamePanel() {
        start(first = "hey_jarvis", selects = 1)
        assertEquals(listOf("hey_jarvis"), ha.active)
        for (id in listOf("alexa", "okay_nabu")) {
            ha.set(id)
            ha.read()
            assertEquals(listOf(id, ""), stored.last())
            assertEquals(listOf(id), ha.active)
        }
        ha.set("not_a_word")
        ha.read()
        assertEquals("an unknown one is ignored", listOf("okay_nabu"), ha.active)
        // None, as its set_wake_words command can send.
        ha.set()
        ha.read()
        assertEquals(emptyList<String>(), ha.active)
        ha.set("alexa")
        ha.read()
        assertEquals("the one it shows", "alexa", ha.active.first())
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

    // ---- which select has which word

    @Test fun homeAssistantsListIsPutBackInItsPlaces() {
        fun place(first: String, second: String, vararg ids: String) = SelectPicks(listOf(first, second), 2).apply { accept(ids.toList()) }.places
        // It sends its selects' picks in the order they were made, not the selects'.
        assertEquals(listOf("a", "b"), place("a", "b", "b", "a"))
        assertEquals(listOf("c", "b"), place("a", "b", "b", "c"))
        assertEquals(listOf("a", "c"), place("a", "b", "c", "a"))
        assertEquals(listOf("a", "b"), place("a", "", "a", "b"))
        assertEquals("after another Home Assistant's order too", listOf("a", "b"), place("a", "", "b", "a"))
        assertEquals(listOf("a", "b"), place("", "b", "b", "a"))
        assertEquals("nothing known of either", listOf("c", "d"), place("a", "b", "c", "d"))
        val sure = SelectPicks(listOf("a", ""), 2).apply { accept(listOf("a", "b")) }
        assertEquals("the second was cleared", listOf("a", ""), sure.apply { accept(listOf("a")) }.places)
        sure.accept(listOf("a", "b"))
        assertEquals("the first was cleared", listOf("", "b"), sure.apply { accept(listOf("b")) }.places)
        assertEquals(listOf("c", ""), place("a", "", "c"))
        assertEquals(listOf("", "c"), place("", "b", "c"))
        assertEquals(listOf("", ""), place("a", ""))
        // One word in both, or in one that can't be told.
        for (it in listOf(place("", "", "a"), place("a", "a", "a"), place("a", "b", "a", "a"), place("a", "", "a"), place("a", "b", "a"), place("b", "a", "a")))
            assertEquals(listOf("a", "a"), it)
    }

    /** One step on: what the person sees in the selects, by themselves, and what the panel says it has. */
    private class Selects(val max: Int, first: String) {
        private var picks = SelectPicks(listOf(first, ""), max)
        val shown = mutableListOf(first, "")
        private val shared = linkedMapOf(0 to first).apply { if (first.isEmpty()) clear() }
        fun reported() = picks.places.let { (first, second) -> listOf(first.ifEmpty { second }, second).filter { it.isNotEmpty() } }
        fun pick(select: Int, word: String) {
            shown[select] = word
            if (word.isEmpty()) shared.remove(select) else shared[select] = word
            picks.accept(shared.values.toList())
            read()
        }
        /** The panel starts with what it stored. */
        fun restartPanel() { picks = SelectPicks(picks.places, max); read() }
        /** Home Assistant's selects remember their words, and its list starts over in their order. */
        fun restartHomeAssistant() { shared.clear(); read() }
        private fun read() {
            val active = reported()
            for (i in 0..1) {
                if (i == 0 && active.size == 1 && shown[i].isEmpty()) shown[i] = active[0]
                if (shown[i] !in active) shown[i] = ""
                if (shown[i].isEmpty()) shared.remove(i) else shared[i] = shown[i]
            }
        }
    }

    /** Every sequence of four picks and restarts, from a panel with one word and from one with none. */
    private fun everyFourPicks(max: Int, check: (Selects, Int, String, List<String>) -> Unit) {
        val restarts = listOf(-1 to "the panel", -1 to "Home Assistant")
        val picks = listOf(0, 1).flatMap { s -> listOf("", "a", "b", "c").map { s to it } } + restarts
        for (first in listOf("a", "")) for (n in 0 until picks.size * picks.size * picks.size * picks.size) {
            val ha = Selects(max, first)
            var rest = n
            repeat(4) {
                val step = picks[rest % picks.size]
                rest /= picks.size
                if (step in restarts) {
                    val before = ha.shown.toList()
                    if (step == restarts[0]) ha.restartPanel() else ha.restartHomeAssistant()
                    assertEquals("a restart changes nothing", before, ha.shown)
                    return@repeat
                }
                val (select, word) = step
                if (ha.shown[select] == word) return@repeat // no pick
                val want = ha.shown.toMutableList().also { it[select] = word }
                ha.pick(select, word)
                check(ha, select, word, want)
            }
        }
    }

    @Test fun whateverIsPickedTheSelectsKeepIt() = everyFourPicks(max = 2) { ha, _, _, want ->
        assertEquals(want, ha.shown)
        assertEquals(want.filter { it.isNotEmpty() }.toSet(), ha.reported().toSet())
        if (ha.reported().size == 1) assertEquals("reported once, so the first select's", "", want[1])
    }

    @Test fun onAPanelThatListensForOneTheFirstSelectAlwaysGetsThrough() = everyFourPicks(max = 1) { ha, select, word, _ ->
        if (select == 0) assertEquals(word, ha.shown[0])
        assertTrue("one word at most", ha.reported().distinct().size <= 1)
        for (shown in ha.shown) assertTrue("no select shows a word it doesn't listen for", shown.isEmpty() || shown in ha.reported())
        if (word.isNotEmpty()) assertTrue(ha.reported().isNotEmpty())
    }

    @Test fun theSecondOfTheSameWordInBothStaysWhenTheFirstChanges() {
        start(threshold = 0.5f)
        pick(2, "Okay Nabu")
        pick(1, "Hey Jarvis")
        assertEquals(listOf("Hey Jarvis", "Okay Nabu"), ha.options)
        assertEquals("as the selects show it", listOf("hey_jarvis", "okay_nabu"), stored.last())
        assertEquals(1, assistantFor("hey_jarvis"))
        assertEquals(2, assistantFor("okay_nabu"))
        assertEquals("the second word needs its model's 0.97, not the slider's 0.5", 0, say("okay_nabu" to 0.96f).size)
        assertEquals("Hey Jarvis", say("hey_jarvis" to 0.6f).request().string(5))
    }

    @Test fun clearingTheFirstOfTheSameWordInBothSticks() {
        start()
        pick(2, "Okay Nabu")
        pick(1, none)
        repeat(2) {
            assertEquals("it doesn't jump back", listOf(none, "Okay Nabu"), ha.options)
            assertEquals(2, assistantFor("okay_nabu"))
            reconnect()
        }
    }

    @Test fun aWordPickedInTheSecondSelectAloneIsOnlyThere() {
        for (max in listOf(2, 1)) {
            start(first = "", max = max)
            pick(2, "Hey Jarvis")
            assertEquals(listOf(none, "Hey Jarvis"), ha.options)
            assertEquals(2, assistantFor("hey_jarvis"))
            assertEquals("the panel can't tell which select it is", listOf("hey_jarvis", "hey_jarvis"), stored.last())
            assertEquals("one model", listOf("hey_jarvis"), loads.toList())
            stop()
            // The app starts again with what it stored.
            val options = ha.options
            start(first = stored.last()[0], second = stored.last()[1], max = max, options = options)
            assertEquals(listOf(none, "Hey Jarvis"), ha.options)
            assertEquals(2, assistantFor("hey_jarvis"))
            stop()
            loads.clear()
        }
    }

    /** Which select had which of the two was a guess, and it still is after a restart. */
    @Test fun twoWordsStoredTheOtherWayRoundKeepTheirAssistantsAfterARestart() {
        start(first = "")
        pick(2, "Okay Nabu")
        pick(1, "Hey Jarvis")
        assertEquals("the panel has them the other way round", listOf("okay_nabu", "hey_jarvis"), stored.last())
        val options = ha.options
        stop()
        start(first = "okay_nabu", second = "hey_jarvis", options = options)
        assertEquals(1, assistantFor("hey_jarvis"))
        assertEquals(2, assistantFor("okay_nabu"))
        pick(1, none)
        assertEquals("the first select doesn't take it", listOf(none, "Okay Nabu"), ha.options)
        assertEquals(2, assistantFor("okay_nabu"))
    }

    /** AssistPane.afterCustomWord stores the word that stays in both places. */
    @Test fun aWordStaysInItsSelectWhenTheOtherOneIsGone() {
        prefs.edit().putString(CustomWords.KEY, custom.toJson()).commit()
        start(first = "")
        pick(2, "Okay Nabu")
        pick(1, "Hey Computer")
        prefs.edit().remove(CustomWords.KEY).commit()
        engine.setWords(listOf("okay_nabu", "okay_nabu"))
        settled()
        reconnect()
        assertEquals(listOf(none, "Okay Nabu"), ha.options)
        assertEquals(2, assistantFor("okay_nabu"))
    }

    /** An app from before two words: it stores Home Assistant's pick, sends it back, and later one of its own. */
    @Test fun anAppWithOneWordThatSendsItsStoredWordBackIsReportedOnce() {
        val words = CopyOnWriteArrayList<String>()
        val config = VoiceConfig(threshold = 0.97f, refractoryMs = 0, modelsDir = dir)
        engine = VoiceEngine(RuntimeEnvironment.getApplication(), config, "okay_nabu", { words += it }, launchMicrophone = {}) { Scripted(it.id) }
        panel = VoicePanel(engine)
        engine.controller = panel.controller
        engine.start(muted = false)
        connect()
        pick(1, "Hey Jarvis")
        assertEquals(listOf("hey_jarvis"), words.toList())
        engine.setActive(listOf("hey_jarvis"))
        assertEquals(listOf("hey_jarvis"), engine.activeIds())
        engine.setActive(listOf("alexa"))
        assertEquals(listOf("alexa"), engine.activeIds())
        ha.read().read() // it connects twice, as after a pick on our panels
        assertEquals(listOf("Alexa", none), ha.options)
        assertEquals(listOf("hey_jarvis", "alexa"), words.toList())
    }

    @Test fun aNewHomeAssistantShowsTheWordOrTakesItAgain() {
        start()
        pick(1, "Alexa")
        ha.client.close()
        connect() // another one, or this one after the panel was removed: its selects are empty
        assertEquals("picked in the first select", listOf("Alexa", none), ha.options)
        pick(2, "Hey Jarvis")
        pick(1, none)
        ha.client.close()
        connect()
        assertEquals("the second's can't be put there by a panel", listOf(none, none), ha.options)
        pick(1, "Hey Jarvis")
        assertEquals("so the Assist page says to pick it again", listOf("Hey Jarvis", none), ha.options)
        assertEquals(1, assistantFor("hey_jarvis"))
    }

    @Test fun aWordPickedOnThePanelIsReportedOnce() {
        start(first = "")
        pick(2, "Hey Jarvis")
        engine.setWords(listOf("alexa", ""))
        settled()
        assertEquals("the app has it: it isn't told", listOf("hey_jarvis", "hey_jarvis"), stored.last())
        assertEquals(listOf("alexa"), engine.activeIds())
        ha.read().read() // the panel has Home Assistant connect twice (AssistPane.useWakeWord)
        assertEquals(listOf("Alexa", none), ha.options)
        // What it stored comes back to it, and changes nothing.
        pick(2, "Okay Nabu")
        val loaded = loads.size
        engine.setWords(stored.last())
        settled()
        assertEquals(loaded, loads.size)
    }

    @Test fun onAPanelThatListensForOneTheFirstSelectIsNeverStuck() {
        start(max = 1)
        pick(1, none)
        pick(2, "Hey Jarvis")
        pick(1, "Okay Nabu")
        assertEquals(listOf("Okay Nabu", none), ha.options)
        assertEquals(1, assistantFor("okay_nabu"))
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

    // ---- the check, and what takes its place (the request that waits for the old run's end)

    /** Home Assistant took the check of the second word, whose assistant is its own. */
    private fun secondWordChecked() {
        start(second = "hey_jarvis", flags = 12)
        ha.options[1] = "Hey Jarvis"
        assertEquals("hey_jarvis", say("hey_jarvis" to 0.99f).request().string(6))
        ha.client.startResponse()
        ha.client.event(VoiceEventType.RUN_START)
        ha.client.received()
        assertTrue(panel.controller.checking)
    }

    /** The assistant asks something; returns the phrase the answer's request names. */
    private fun phraseOfTheAnswer(): String {
        ha.client.startResponse()
        ha.client.event(VoiceEventType.INTENT_END, "conversation_id" to "abc", "continue_conversation" to "1")
        ha.client.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/a.mp3")
        ha.client.received()
        panel.finishPlayback!!(true)
        return ha.client.received().request().string(5)
    }

    @Test fun aCheckedSecondWordKeepsItsAssistantForTheAnswerToo() {
        secondWordChecked()
        ha.client.event(VoiceEventType.WAKE_WORD_END)
        ha.client.received()
        assertEquals(2, ha.assistant(phraseOfTheAnswer()))
    }

    @Test fun aTapDuringTheSecondWordsCheckGoesToTheFirstAssistant() {
        secondWordChecked()
        assertTrue(panel.controller.startListening())
        assertEquals("only the stop", false, ha.client.received().request().bool(1))
        ha.client.event(VoiceEventType.WAKE_WORD_END) // too late: nobody waits for that word any more
        ha.client.event(VoiceEventType.RUN_END)
        val request = ha.client.received().request()
        assertEquals("" to "", request.string(5) to request.string(6))
        ha.client.startResponse()
        ha.client.event(VoiceEventType.RUN_START)
        assertEquals("nor does the answer get the second one", "", phraseOfTheAnswer())
    }

    /** The first word was rejected, its RUN_END is still to come, and someone says the second, which can't be checked. */
    @Test fun aSecondWordThatWaitsForTheOldRunsEndStillNamesItsAssistant() {
        prefs.edit().putString(CustomWords.KEY, custom.toJson()).commit()
        start(second = "custom_hey_computer", flags = 12)
        ha.options[1] = "Hey Computer"
        say("okay_nabu" to 0.99f)
        ha.client.startResponse()
        ha.client.event(VoiceEventType.RUN_START)
        ha.client.event(VoiceEventType.WAKE_WORD_REJECTED)
        ha.client.received()
        assertEquals("it waits", emptyList<HaClient.Frame>(), say("custom_hey_computer" to 0.99f))
        ha.client.event(VoiceEventType.RUN_END)
        assertEquals(2, ha.assistant(ha.client.received().request().string(5)))
        ha.client.startResponse()
        ha.client.event(VoiceEventType.RUN_START)
        assertEquals("and the answer goes there too", 2, ha.assistant(phraseOfTheAnswer()))
    }

    /** The second assistant's question waits for a tap, and Home Assistant checks the first word. */
    private fun firstWordCheckedWhileAQuestionWaits() {
        secondWordChecked()
        panel.elsewhere = true
        ha.client.event(VoiceEventType.WAKE_WORD_END)
        ha.client.event(VoiceEventType.INTENT_END, "conversation_id" to "abc", "continue_conversation" to "1")
        ha.client.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/a.mp3")
        ha.client.event(VoiceEventType.RUN_END)
        ha.client.received()
        panel.finishPlayback!!(true)
        ha.client.received()
        assertEquals(VoiceEvent.Question, panel.events.last())
        assertEquals("okay_nabu", say("okay_nabu" to 0.99f).request().string(6))
        ha.client.startResponse()
        ha.client.event(VoiceEventType.RUN_START)
        ha.client.received()
        assertTrue(panel.controller.checking)
        assertEquals("the question still shows", VoiceEvent.Question, panel.events.last())
    }

    @Test fun aWordThatWasNotSaidLeavesTheQuestionAsItWas() {
        firstWordCheckedWhileAQuestionWaits()
        ha.client.event(VoiceEventType.WAKE_WORD_REJECTED)
        ha.client.event(VoiceEventType.RUN_END)
        ha.client.received()
        assertEquals(VoiceEvent.Question, panel.events.last())
        assertTrue(panel.controller.answerQuestion())
        assertEquals("the one that asked", 2, ha.assistant(ha.client.received().request().string(5)))
    }

    /** #5544: whether Home Assistant turns the word down before or after the app would listen makes no difference. */
    @Test fun fromAWakeWordOnTheQuestionWaitsForAPerson() {
        firstWordCheckedWhileAQuestionWaits()
        assertFalse("while it is checked", panel.controller.answerByItself { false })
        ha.client.event(VoiceEventType.WAKE_WORD_REJECTED)
        ha.client.event(VoiceEventType.RUN_END)
        ha.client.received()
        assertFalse("and after it", panel.controller.answerByItself { false })
        assertTrue(ha.client.received().none { it.type == Msg.VOICE_ASSISTANT_REQUEST })
        assertEquals(VoiceEvent.Question, panel.events.last())
        assertTrue("a tap answers", panel.controller.answerQuestion())
        ha.client.startResponse()
        ha.client.event(VoiceEventType.RUN_START)
        ha.client.event(VoiceEventType.INTENT_END, "conversation_id" to "abc", "continue_conversation" to "1")
        ha.client.event(VoiceEventType.TTS_END, "url" to "http://192.0.2.1/b.mp3")
        ha.client.event(VoiceEventType.RUN_END)
        ha.client.received()
        panel.finishPlayback!!(true)
        assertEquals(VoiceEvent.Question, panel.events.last())
        assertTrue("the next question starts afresh", panel.controller.answerByItself { false })
    }

    @Test fun theTapOnTheQuestionTakesOverFromACheck() {
        firstWordCheckedWhileAQuestionWaits()
        assertTrue(panel.controller.answerQuestion())
        assertEquals("only the stop", false, ha.client.received().request().bool(1))
        assertEquals(VoiceEvent.Listening, panel.events.last())
        ha.client.event(VoiceEventType.RUN_END)
        assertEquals("the one that asked", 2, ha.assistant(ha.client.received().request().string(5)))
    }

    @Test fun aWordThatWasSaidTakesTheQuestionAway() {
        firstWordCheckedWhileAQuestionWaits()
        ha.client.event(VoiceEventType.WAKE_WORD_END)
        ha.client.received()
        assertEquals(VoiceEvent.Listening, panel.events.last())
        panel.controller.cancel()
        assertFalse(panel.controller.answerQuestion())
    }

    /** It ends by its own clock, also when a check was running at that moment. */
    @Test fun aQuestionThatRanOutDuringACheckGoesAfterIt() {
        firstWordCheckedWhileAQuestionWaits()
        panel.now += 30_000
        panel.controller.tick()
        assertFalse("the check took too long", panel.controller.checking)
        panel.controller.tick()
        assertEquals(VoiceEvent.Idle, panel.events.last())
        assertFalse(panel.controller.answerQuestion())
    }
}
