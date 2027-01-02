package dev.glassworks.assist

import android.app.Application
import com.sun.net.httpserver.HttpServer
import dev.glassworks.device.UrlPlayer
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.ProtoWriter
import dev.glassworks.esphome.WakeWordInfo
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.paneRow
import dev.glassworks.manage.text
import dev.glassworks.pane.PaneContext
import dev.glassworks.pane.SettingsItem
import dev.glassworks.platform.AppBuild
import dev.glassworks.s1.PanePrefs
import dev.glassworks.voice.CustomWord
import dev.glassworks.voice.CustomWords
import dev.glassworks.voice.MicroModel
import dev.glassworks.voice.VoiceAssistantController
import dev.glassworks.voice.VoiceConfig
import dev.glassworks.voice.VoiceInput
import dev.glassworks.voice.VoiceReadiness
import dev.glassworks.voice.WakeWords
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The custom wake word (#2528) end to end on the panel's side: added on the Manage page or through Home Assistant's text
 * entity, shown while it downloads and when it fails, offered in the wake word choice, and removed. The model comes from a
 * server on this machine; TensorFlow Lite can't load it in a JVM test, so a download ends at the check and the library's own
 * tests cover a word that is accepted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistCustomWordTest {
    private val app = RuntimeEnvironment.getApplication()
    private val prefs = PanePrefs(app).voice
    private val file get() = PanePrefs(app).paneFile("assist")
    private val input = FakeInput()
    private var reconnects = 0
    private var published = 0
    private var created: VoiceConfig? = null
    private lateinit var pane: AssistPane
    private lateinit var server: HttpServer
    private val gate = CountDownLatch(1)
    private val model = ByteArray(40_000) { (it * 7).toByte() }
    private val manifest = """{"type":"micro","wake_word":"Hey Computer","model":"hey.tflite","trained_languages":["de"],"version":2,
        "micro":{"probability_cutoff":0.93,"sliding_window_size":7,"feature_step_size":10}}"""

    @Before fun setUp() {
        prefs.wakeWord = "hey_jarvis"
        prefs.micMuted = false
        file.edit().remove(CustomWords.KEY).commit()
        File(VoiceConfig.defaultModelsDir(app), "custom").deleteRecursively()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/hey.json") { ex -> val b = manifest.toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) } }
            // A slow model: 10 kB, then it waits for the test, so the page can be read halfway.
            createContext("/hey.tflite") { ex ->
                ex.sendResponseHeaders(200, model.size.toLong())
                ex.responseBody.use { out ->
                    out.write(model, 0, 10_000); out.flush()
                    gate.await(10, TimeUnit.SECONDS)
                    out.write(model, 10_000, model.size - 10_000)
                }
            }
            start()
        }
        pane = pane()
    }

    private fun pane(maxWakeWords: Int = 2) = AssistPane(
        ctx = PaneContext(
            app, PanePrefs(app)::paneFile,
            DeviceIdentity(
                name = "test", friendlyName = "Test", macAddress = "02:00:00:00:00:01", esphomeVersion = "x",
                compilationTime = "x", manufacturer = "x", model = "x", voiceFeatures = 0,
            ),
            publishStates = { published++ }, emit = {}, entitiesChanged = { reconnects++ }, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        ),
        player = object : UrlPlayer {
            override fun play(urls: List<String>, onDone: (Boolean) -> Unit) {}
            override fun stop() {}
        },
        speaker = object : SpeakerMedia {
            override val playing = false
            override val announcing = false
            override fun pause() {}
            override fun resume() {}
        },
        resolveUrl = { it }, wakeChime = {}, onVoiceEvent = {},
        createInput = { cfg, _, _ -> created = cfg; input },
        maxWakeWords = maxWakeWords,
    )

    @After fun tearDown() {
        gate.countDown()
        pane.stop()
        server.stop(0)
        File(VoiceConfig.defaultModelsDir(app), "custom").deleteRecursively()
    }

    private val url get() = "http://127.0.0.1:${server.address.port}/hey.json"
    private val key = "custom-word/custom-word-address"

    private fun manage(): ManageFixture.Browser {
        val def = AssistDefinition(PanePrefs(app).paneFile("assist"))
        val f = ManageFixture()
        f.statusFn = { def.settings(pane).single().let { sec -> f.status.copy(panes = listOf(paneRow("assist", sec)), sections = listOf(sec)) } }
        return f.Browser().also { it.signInWithHa() }
    }

    private fun section() = AssistDefinition(PanePrefs(app).paneFile("assist")).settings(pane).single()
    private fun group() = section().items.filterIsInstance<SettingsItem.Group>().single { it.title == "Custom wake word" }

    private fun settled() {
        val until = System.currentTimeMillis() + 10_000
        while (pane.customWords.progress != null && System.currentTimeMillis() < until) Thread.sleep(10)
        assertNull("still downloading", pane.customWords.progress)
    }

    /** A word as the library leaves it after an add: its record in the panel's settings and its model on disk. */
    private fun installed(): CustomWord {
        val w = CustomWord(url, MicroModel(CustomWords.idFor("Hey Computer"), "Hey Computer", "", 0.93f, 7), listOf("de"))
        val bytes = ByteArray(4_000) { it.toByte() }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { b -> "%02x".format(b) }
        val word = w.copy(model = w.model.copy(sha256 = sha))
        val modelFile = pane.customWords.modelFile(word)
        modelFile.parentFile!!.mkdirs()
        modelFile.writeBytes(bytes)
        file.edit().putString(CustomWords.KEY, word.toJson()).commit()
        return word
    }

    @Test fun theEngineIsGivenTheWordsToOffer() {
        pane.start()
        assertSame(pane.customWords, created!!.customWords)
    }

    /** An example address in the row would look like one somebody set. */
    @Test fun anAddressNobodySetSaysNotSet() {
        fun all(items: List<SettingsItem>): List<SettingsItem> = items.flatMap { if (it is SettingsItem.Group) all(it.items) else listOf(it) }
        val addresses = all(section().items).filterIsInstance<SettingsItem.Text>().filter { it.kind == SettingsItem.TextKind.ADDRESS }
        assertTrue("the word's and the sounds'", addresses.size >= 2)
        for (row in addresses) assertEquals(row.title, "Not set", row.shown(row.value()))
    }

    @Test fun nothingAddedTheManagePageSaysHowAndDoesNotReload() {
        val page = manage().get("/assist").text()
        assertTrue(page, page.contains("Custom wake word"))
        assertTrue(page, page.contains("None added. Paste the address of a microWakeWord manifest"))
        assertTrue(page, page.contains("Manifest address"))
        assertFalse("no bar, no reload", page.contains("http-equiv=\"refresh\"") || page.contains("class=\"mt\""))
        assertFalse("nothing to remove or try again", page.contains("Remove the custom word") || page.contains("Add it again"))
    }

    @Test fun addingOnTheManagePageShowsTheDownloadAndThePageFollowsIt() {
        pane.start()
        val b = manage()
        val r = b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "assist", "key" to key, "value" to url))
        assertEquals(url, "/assist", r.headers["Location"])
        val until = System.currentTimeMillis() + 10_000
        while ((pane.customWords.progress?.done ?: 0) == 0L && System.currentTimeMillis() < until) Thread.sleep(10)
        val page = b.get("/assist").text()
        assertTrue(page, page.contains("Downloading the model · 25% (10 kB of 39 kB)"))
        assertTrue("the bar", page.contains("<i class=\"mt\"><i style=\"width:25%\"></i></i>"))
        assertTrue("it reloads itself and says what it follows", page.contains("<meta http-equiv=\"refresh\" content=\"3;url=/assist\">"))
        assertTrue(page, page.contains("to follow the download."))
        assertTrue("the address is shown", page.contains(url))
        gate.countDown()
        settled()
        // TensorFlow Lite can't load a model on a JVM, so the check refuses it: a failure the page explains.
        val after = b.get("/assist").text()
        assertTrue(after, after.contains("Not added. The download isn&#39;t a microWakeWord model.") || after.contains("Not added. The download isn't a microWakeWord model."))
        assertFalse("no reload once it is over", after.contains("http-equiv=\"refresh\""))
        assertTrue("Try again is offered, with the address", after.contains("Add it again") && after.contains("Try again"))
        assertEquals("a failure doesn't change the wake words", 0, reconnects)
        assertNull(pane.customWords.word)
    }

    @Test fun anAddressThatIsNotWebIsRefusedWithAReason() {
        val b = manage()
        b.post("/settings", mapOf("csrf" to b.csrf(), "section" to "assist", "key" to key, "value" to "ftp://example.org/x.json"))
        settled()
        val page = b.get("/assist").text()
        assertTrue(page, page.contains("Not added. That isn&#39;t an http:// or https:// address.") || page.contains("Not added. That isn't an http:// or https:// address."))
    }

    @Test fun anInstalledWordShowsItsHashIsPickableAndRemovable() {
        val word = installed()
        prefs.wakeWord = word.model.id
        val items = group().items
        assertEquals(url, (items[0] as SettingsItem.Text).value())
        assertEquals("“Hey Computer” is on the panel · cutoff 0.93, window 7", (items[1] as SettingsItem.Info).detail())
        val hash = items.filterIsInstance<SettingsItem.Info>().single { it.title() == "SHA-256" }
        assertEquals(word.model.sha256, hash.detail())
        val choice = section().items.filterIsInstance<SettingsItem.Group>().flatMap { it.items }.filterIsInstance<SettingsItem.Choice>().single { it.title == "Wake word" }
        assertEquals(listOf("okay_nabu", "hey_jarvis", "alexa", "hey_mycroft", word.model.id, ""), choice.options().map { it.first })
        assertEquals("Hey Computer", choice.options().single { it.first == word.model.id }.second)
        assertEquals("the word's own cutoff is the default threshold", 0.93f, prefs.defaultThreshold, 0f)
        val remove = items.filterIsInstance<SettingsItem.Action>().single { it.title == "Remove the custom word" }
        assertEquals("Remove “Hey Computer”?", remove.confirm!!.title)
        var said: String? = "not called"
        remove.run { said = it }
        assertNull(said)
        assertNull(pane.customWords.word)
        assertFalse("its model is deleted", pane.customWords.modelFile(word).exists())
        assertEquals("the word in use was the custom one, so the panel goes back to the default", WakeWords.DEFAULT, prefs.wakeWord)
        assertTrue("Home Assistant reads the wake words again", reconnects > 0)
    }

    @Test fun removingAnotherWordKeepsTheActiveOne() {
        installed()
        prefs.wakeWord = "alexa"
        pane.removeCustomWord()
        assertEquals("alexa", prefs.wakeWord)
        assertEquals("Home Assistant still needs to stop offering the word", 1, reconnects)
    }

    @Test fun homeAssistantsTextEntityAddsAndClears() {
        val word = installed()
        val e = pane.entities().single { it.objectId == "custom_wake_word_url" }
        assertTrue("off until somebody wants it", e.disabledByDefault)
        assertEquals(url, e.shownState())
        e.command(ProtoMessage(ProtoWriter().string(2, "").toByteArray()))
        assertNull(pane.customWords.word)
        assertFalse(pane.customWords.modelFile(word).exists())
        assertEquals("", e.shownState())
        // A new address starts a download; an unusable one shows why, and the entity keeps what was typed.
        e.command(ProtoMessage(ProtoWriter().string(2, "gopher://x").toByteArray()))
        settled()
        assertEquals("gopher://x", e.shownState())
        assertNotNull(pane.customWords.problem)
    }

    @Test fun theEntityIsAlongsideTheVoiceOnesAndTooLongAnAddressReadsUnknown() {
        assertEquals(
            listOf("mute_microphone", "wake_sound", "voice_overlay", "mic_gain", "wake_word_threshold", "voice_status", "custom_wake_word_url", "timer_sound", "wake_sound_url", "timer_sound_url", "reply_speaker", "reply_after_question", "reply_extra_wait"),
            pane.entities().map { it.objectId },
        )
        installed()
        file.edit().putString(
            CustomWords.KEY, CustomWord.fromJson(file.getString(CustomWords.KEY, null))!!.copy(url = "http://x/" + "a".repeat(300)).toJson(),
        ).commit()
        assertNull(pane.entities().single { it.objectId == "custom_wake_word_url" }.shownState())
    }

    @Test fun replacingTheWordInUseReloadsItAndAnotherPhraseTakesOver() {
        val word = installed()
        prefs.wakeWord = word.model.id
        pane.start()
        input.retries = 0
        // The same phrase again (its model changed at its address): the engine loads the new model.
        pane.customWords.onChanged!!.invoke(true)
        assertEquals(1, input.retries)
        // Another phrase in its place: the panel follows it.
        val other = word.copy(model = word.model.copy(id = "custom_hallo_welt", phrase = "Hallo Welt"))
        file.edit().putString(CustomWords.KEY, other.toJson()).commit()
        pane.customWords.onChanged!!.invoke(true)
        assertEquals("custom_hallo_welt", prefs.wakeWord)
    }

    @Test fun aLegacyFileOfACustomNameIsNeverReplaced() {
        // An openWakeWord file named custom_… on the panel is another word: the URL word coming or going leaves it (#3217).
        val legacy = File(VoiceConfig.defaultModelsDir(app), "custom_kitchen.tflite").apply { parentFile!!.mkdirs(); writeText("x") }
        try {
            prefs.wakeWord = "custom_kitchen"
            pane.start()
            installed()
            pane.customWords.onChanged!!.invoke(true)
            pane.removeCustomWord()
            assertEquals("custom_kitchen", prefs.wakeWord)
        } finally {
            legacy.delete()
        }
    }

    @Test fun aSelectionWhoseWordWasReplacedFollowsTheNewOneAtStart() {
        // Stopped after "Hallo Welt" replaced the selected "Hey Computer", before the selection moved: the record is Hallo
        // Welt's, the selection still Hey Computer's, and the start follows the word.
        val word = installed()
        prefs.wakeWord = word.model.id
        val other = word.copy(model = word.model.copy(id = "custom_hallo_welt", phrase = "Hallo Welt"))
        file.edit().putString(CustomWords.KEY, other.toJson()).commit()
        pane.start()
        assertEquals("custom_hallo_welt", prefs.wakeWord)
    }

    @Test fun aSelectionWhoseWordIsGoneGoesBackToTheDefaultAtStart() {
        // Stopped between removing the word and moving the selection: the next start moves it.
        prefs.wakeWord = "custom_hey_computer"
        pane.start()
        assertEquals("hey_jarvis", prefs.wakeWord)
    }

    // ---- the second word (#5422)

    private fun words() = prefs.wakeWord to prefs.secondWakeWord

    @Test fun aSecondWordThatWasTheCustomOneIsClearedWhenItGoesOrChanges() {
        // Home Assistant's second select wouldn't follow the panel to another word: that one would get the first assistant.
        for (gone in listOf(true, false)) {
            val word = installed()
            prefs.setWakeWords("okay_nabu", word.model.id)
            if (gone) pane.removeCustomWord() else {
                val other = word.copy(model = word.model.copy(id = "custom_hallo_welt", phrase = "Hallo Welt"))
                file.edit().putString(CustomWords.KEY, other.toJson()).commit()
                pane.customWords.onChanged!!.invoke(true)
            }
            assertEquals("okay_nabu" to "", words())
            // The two may have been the other way round: once, Home Assistant's first select would take the one that stays.
            assertEquals("it stays in its select", listOf("okay_nabu", "okay_nabu"), prefs.wakeWordPlaces)
        }
        // Stopped before it was cleared: the next start does it.
        prefs.setWakeWords("okay_nabu", "custom_hey_computer")
        val before = reconnects
        pane.start()
        assertEquals("okay_nabu" to "", words())
        assertEquals("starting asks Home Assistant for nothing", before, reconnects)
    }

    @Test fun aSecondWordWithANewModelUnderTheSameNameStays() {
        val word = installed()
        prefs.setWakeWords("okay_nabu", word.model.id)
        pane.start()
        input.retries = 0
        pane.customWords.onChanged!!.invoke(true)
        assertEquals("okay_nabu" to word.model.id, words())
        assertEquals("the engine loads the new model", 1, input.retries)
    }

    @Test fun aFirstWordThatWasTheCustomOneNeverBecomesTheSecondOnesDouble() {
        installed().let { prefs.setWakeWords(it.model.id, "alexa") }
        pane.removeCustomWord()
        assertEquals("hey_jarvis" to "alexa", words())
        installed().let { prefs.setWakeWords(it.model.id, "hey_jarvis") }
        pane.removeCustomWord()
        assertEquals("the default is taken: the other word goes on alone", "" to "hey_jarvis", words())
    }

    @Test fun theManagePageShowsTheSecondWordAndWhereToPickIt() {
        fun page() = manage().get("/assist").text().replace("&#39;", "'")
        val pick = "open this panel's device page in Home Assistant and pick Wake word 2 and Assistant 2"
        page().let {
            assertTrue(it, "Second wake word" in it && pick in it)
            assertTrue("one word is still picked here", "Listening%2FWake+word" in it)
        }
        prefs.setWakeWords("okay_nabu", "hey_jarvis")
        page().let {
            assertTrue(it, "Listening for “Okay Nabu” and “Hey Jarvis”" in it)
            assertTrue("why there is no choice here", "“Hey Jarvis”. With two wake words, you pick both on this panel's device page in Home Assistant" in it)
            assertFalse("a pick here wouldn't reach Home Assistant's selects", "Listening%2FWake+word" in it)
            assertTrue(it, "“Hey Jarvis” uses its model's own threshold." in it)
            assertFalse("both can be checked", "second check" in it)
            assertTrue(it, "If Home Assistant shows no wake word for this panel, pick both there again." in it)
        }
        val word = installed()
        prefs.setWakeWords("okay_nabu", word.model.id)
        page().let {
            assertTrue(it, "“Hey Computer”. With two wake words" in it)
            assertTrue(it, "If you use Home Assistant's second check of wake words, it's off for both of them, because it can't check “Hey Computer”." in it)
        }
        prefs.setWakeWords("", "hey_jarvis")
        page().let {
            assertTrue("alone in the second place", "Listening for “Hey Jarvis”" in it)
            assertTrue(it, "“Hey Jarvis” is the second wake word and uses its model's own threshold, so this has no effect right now." in it)
            assertTrue(it, "If Home Assistant shows no wake word for this panel, pick “Hey Jarvis” there again." in it)
        }
        prefs.setWakeWords("okay_nabu", "")
        assertFalse("Home Assistant takes this one by itself", "for this panel, pick" in page())
    }

    /** The list was open on the panel when Home Assistant picked the second word: its selects wouldn't follow a pick here. */
    @Test fun aChoiceOpenedBeforeTheSecondWordCameChangesNothing() {
        fun choice() = AssistDefinition(file).settings(pane).single().items.filterIsInstance<SettingsItem.Group>().flatMap { it.items }
            .filterIsInstance<SettingsItem.Choice>().single()
        val open = choice()
        val said = ArrayList<String?>()
        open.save("okay_nabu") { said += it }
        assertEquals("one word: picked here", "okay_nabu" to "", words())
        prefs.setWakeWords("okay_nabu", "hey_jarvis")
        val before = reconnects
        open.save("alexa") { said += it }
        assertEquals("okay_nabu" to "hey_jarvis", words())
        assertEquals("nothing asked of Home Assistant", before, reconnects)
        assertNull(said[0])
        assertEquals("“Hey Jarvis”. With two wake words, you pick both on this panel's device page in Home Assistant, next to their assistants.", said[1])
    }

    @Test fun oneWordInBothPlacesIsOneWord() {
        // The engine stores it so when Home Assistant may have the word in either of its selects.
        prefs.setWakeWords("hey_jarvis", "hey_jarvis")
        assertEquals("hey_jarvis" to "", words())
        assertEquals(listOf("hey_jarvis", ""), pane.wakeWords)
        val page = manage().get("/assist").text().replace("&#39;", "'")
        assertTrue(page, "Listening for “Hey Jarvis”" in page)
        assertTrue("it can be picked here", "Listening%2FWake+word" in page)
        assertFalse("the threshold is its own", "has no effect" in page)
        assertTrue(page, "pick “Hey Jarvis” there again" in page)
        pane.useWakeWord("alexa")
        assertEquals("a pick here is the first select's", listOf("alexa", ""), prefs.wakeWordPlaces)
        prefs.setWakeWords("custom_gone", "custom_gone")
        pane.start()
        assertEquals("a custom word that went away", listOf("hey_jarvis", ""), prefs.wakeWordPlaces)
    }

    /**
     * The names of Home Assistant's own selects, `wake_word_n` and `pipeline_n` in esphome/translations of the 2026.12.4
     * wheel, not ours. Italian and Polish have none there, so Home Assistant shows English. Another version's
     * may differ (docs/research/two-wake-words.md).
     */
    @Test fun theSelectsAreNamedAsHomeAssistantNamesThem() {
        val names = mapOf(
            "en" to ("Wake word 2" to "Assistant 2"), "de" to ("Aktivierungswort 2" to "Assistent 2"), "es" to ("Palabra de activación 2" to "Assistant 2"),
            "fr" to ("Mot de réveil 2" to "Assistant 2"), "it" to ("Wake word 2" to "Assistant 2"), "nl" to ("Wake word 2" to "Assistent 2"),
            "pl" to ("Wake word 2" to "Assistant 2"), "pt-BR" to ("Palavra de ativação 2" to "Assistente 2"), "sv" to ("Väckningsord 2" to "Assistent 2"),
        )
        for ((language, name) in names) {
            val texts = org.json.JSONObject(AssistDefinition::class.java.getResource("/dev/glassworks/i18n/assist/$language.json")!!.readText())
            for (key in listOf("assist.second.none", "assist.second.one")) assertTrue("$language $key", name.first in texts.getString(key))
            assertTrue(language, name.second in texts.getString("assist.second.none"))
            // The first select has no number, and French another word.
            val first = if (language == "fr") "Mot d’activation" else name.first.removeSuffix(" 2")
            assertTrue("$language, the first select", first in texts.getString("assist.second.one").replace(name.first, ""))
        }
    }

    @Test fun aPanelThatListensForOneSaysWhyHomeAssistantsSecondPickJumpsBack() {
        pane = pane(maxWakeWords = 1)
        val page = manage().get("/assist").text()
        assertTrue(page, "This panel listens for one wake word. Home Assistant shows Wake word 2 for every panel, but a pick there jumps back while Wake word is set." in page)
        assertFalse("nothing to add here", "Assistant 2" in page)
        assertTrue(page, "Listening%2FWake+word" in page)
    }

    @Test fun theCheckIsOnlyMentionedWhenTheOtherWordLosesIt() {
        val custom = CustomWord(url, MicroModel("custom_hey_computer", "Hey Computer", "ab".repeat(32), 0.9f, 5))
        fun lost(first: String, second: String) = "second check" in AssistDefinition.secondLine(first, second, custom)
        assertTrue(lost("okay_nabu", "custom_hey_computer"))
        assertTrue(lost("custom_hey_computer", "okay_nabu"))
        assertTrue("Voice Support has no model for it", lost("okay_nabu", "alexa"))
        assertFalse(lost("okay_nabu", "hey_mycroft"))
        assertFalse("neither had it", lost("alexa", "custom_hey_computer"))
        assertFalse(lost("", "custom_hey_computer"))
        assertFalse(lost("custom_hey_computer", ""))
    }

    private class FakeInput : VoiceInput {
        override var controller: VoiceAssistantController? = null
        override var threshold = 0.5f
        override var onError: ((String) -> Unit)? = null
        override var readiness: VoiceReadiness = VoiceReadiness.Starting
        override var onReadiness: ((VoiceReadiness) -> Unit)? = null
        var retries = 0
        override fun retryNow() { retries++ }
        override fun start(muted: Boolean) {}
        override fun stop() {}
        override fun setMuted(m: Boolean) {}
        override fun setGain(g: Float) {}
        override fun available() = WakeWords.MICRO.map { WakeWordInfo(it.id, it.phrase) }
        override fun activeIds() = emptyList<String>()
        override fun setActive(ids: List<String>) {}
    }
}
