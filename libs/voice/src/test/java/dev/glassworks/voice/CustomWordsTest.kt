package dev.glassworks.voice

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val MANIFEST = """{
  "type": "micro", "wake_word": "Hey Computer", "author": "Someone", "model": "hey_computer.tflite",
  "trained_languages": ["de", "en"], "version": 2,
  "micro": { "probability_cutoff": 0.93, "sliding_window_size": 7, "feature_step_size": 10, "tensor_arena_size": 22860 }
}"""

private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

/** What a manifest must say for the panel to run its model, as ESPHome's `micro_wake_word` reads it. */
class CustomManifestTest {
    private val at = URL("http://homeassistant.local:8123/local/words/hey_computer.json")
    private fun parse(json: String) = ParsedManifest.of(at, json)
    private fun refused(json: String): ManifestProblem = (runCatching { parse(json) }.exceptionOrNull() as ManifestException).problem

    @Test fun readsTheValuesAndFindsTheModelNextToTheManifest() {
        val m = parse(MANIFEST)
        assertEquals("Hey Computer", m.phrase)
        assertEquals(0.93f, m.cutoff, 0f)
        assertEquals(7, m.window)
        assertEquals(listOf("de", "en"), m.languages)
        assertEquals("http://homeassistant.local:8123/local/words/hey_computer.tflite", m.model.toString())
    }

    @Test fun aFullModelAddressIsKept() {
        val m = parse(MANIFEST.replace("hey_computer.tflite", "https://example.org/m/x.tflite"))
        assertEquals("https://example.org/m/x.tflite", m.model.toString())
    }

    @Test fun languagesDefaultToEnglish() {
        assertEquals(listOf("en"), parse(MANIFEST.replace("\"trained_languages\": [\"de\", \"en\"],", "")).languages)
    }

    @Test fun theOfficialManifestsShapeIsTaken() {
        // esphome/micro-wake-word-models, models/v2/okay_nabu.json
        val official = """{"type":"micro","wake_word":"Okay Nabu","author":"Kevin Ahrendt","website":"https://www.kevinahrendt.com/",
            "model":"okay_nabu.tflite","trained_languages":["en"],"version":2,
            "micro":{"probability_cutoff":0.97,"sliding_window_size":5,"feature_step_size":10,"tensor_arena_size":22860,"minimum_esphome_version":"2024.7.0"}}"""
        val m = parse(official)
        assertEquals(0.97f, m.cutoff, 0f)
        assertEquals(5, m.window)
    }

    @Test fun refusesWhatItCantRun() {
        assertEquals(ManifestProblem.NotJson, refused("<html>"))
        assertEquals(ManifestProblem.WrongType, refused(MANIFEST.replace("\"micro\",", "\"openwakeword\",")))
        assertEquals(ManifestProblem.Unsupported, refused(MANIFEST.replace("\"version\": 2", "\"version\": 1")))
        assertEquals(ManifestProblem.Unsupported, refused(MANIFEST.replace("\"version\": 2,", "")))
        assertEquals(ManifestProblem.Unsupported, refused(MANIFEST.replace("\"feature_step_size\": 10", "\"feature_step_size\": 20")))
        assertEquals(ManifestProblem.NoPhrase, refused(MANIFEST.replace("\"Hey Computer\"", "\" \"")))
        assertEquals(ManifestProblem.NoModel, refused(MANIFEST.replace("\"model\": \"hey_computer.tflite\",", "")))
        assertEquals(ManifestProblem.NoModel, refused(MANIFEST.replace("hey_computer.tflite", "file:///sdcard/x.tflite")))
        assertEquals(ManifestProblem.Cutoff, refused(MANIFEST.replace("0.93", "0")))
        assertEquals(ManifestProblem.Cutoff, refused(MANIFEST.replace("0.93", "1.5")))
        assertEquals(ManifestProblem.Cutoff, refused(MANIFEST.replace("\"probability_cutoff\": 0.93,", "")))
        assertEquals(ManifestProblem.Window, refused(MANIFEST.replace("\"sliding_window_size\": 7", "\"sliding_window_size\": 0")))
        assertEquals(ManifestProblem.Window, refused(MANIFEST.replace("\"sliding_window_size\": 7", "\"sliding_window_size\": 99")))
    }

    @Test fun idsAreCustomAndTheLettersOfThePhrase() {
        assertEquals("custom_hey_computer", CustomWords.idFor("Hey Computer"))
        assertEquals("custom_mein_wort_2", CustomWords.idFor("  Mein  Wort!! 2 "))
        assertEquals("custom_hallo_welt", CustomWords.idFor("Hallo, Welt"))
        assertEquals("custom_word", CustomWords.idFor("???"))
        assertTrue(CustomWords.idFor("x".repeat(200)).length <= "custom_".length + 40)
    }

    @Test fun aWordSurvivesItsStoredForm() {
        val w = CustomWord("https://example.org/w.json", MicroModel("custom_w", "W", "ab".repeat(32), 0.9f, 4), listOf("de"))
        assertEquals(w, CustomWord.fromJson(w.toJson()))
        assertNull(CustomWord.fromJson("not json"))
        assertNull(CustomWord.fromJson(null))
        assertNull(CustomWord.fromJson("{}"))
    }
}

/** Adding and removing the custom word: what is saved, what is shown meanwhile, and what a failure leaves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomWordsTest {
    private val dir: File = Files.createTempDirectory("custom").toFile()
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("custom-test-${System.nanoTime()}", 0)
    private val model = ByteArray(40_000) { (it * 31).toByte() }
    private val files = HashMap<String, ByteArray>()
    private val gate = CountDownLatch(1)
    private var hold = false
    private val loaded = CopyOnWriteArrayList<String>()
    private var notAModel = false

    private fun words() = CustomWords(
        dir, prefs,
        fetch = { url: URL ->
            val body = files[url.toString()] ?: throw dev.glassworks.voice.HttpStatusException(404)
            // A slow server: holds the model's bytes until the test lets go, so progress can be seen.
            val stream = if (hold && url.path.endsWith(".tflite")) object : ByteArrayInputStream(body) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos > 0) gate.await(5, TimeUnit.SECONDS)
                    return super.read(b, off, minOf(len, 10_000))
                }
            } else ByteArrayInputStream(body)
            Fetch(stream, body.size.toLong())
        },
        validate = { f, m -> loaded += m.id; if (notAModel) throw IllegalArgumentException("input [1, 3]") },
    ).also { w -> w.onChanged = { changes += it } }

    private val changes = CopyOnWriteArrayList<Boolean>()
    private val url = "http://homeassistant.local:8123/local/words/hey_computer.json"

    private fun serve(manifest: String = MANIFEST, bytes: ByteArray = model) {
        files[url] = manifest.toByteArray()
        files["http://homeassistant.local:8123/local/words/hey_computer.tflite"] = bytes
    }

    private fun idle(w: CustomWords) {
        val until = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < until) {
            Thread.sleep(10)
            if (w.progress == null) return
        }
        throw AssertionError("still working: ${w.progress}")
    }

    @Test fun addingDownloadsChecksAndSavesTheWordWithTheHashItWasGiven() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val word = w.word!!
        assertEquals("custom_hey_computer", word.model.id)
        assertEquals("Hey Computer", word.model.phrase)
        assertEquals(sha(model), word.model.sha256)
        assertEquals(0.93f, word.model.cutoff, 0f)
        assertEquals(7, word.model.window)
        assertEquals(url, word.url)
        assertEquals(listOf("de", "en"), word.languages)
        assertTrue(w.modelFile(word).readBytes().contentEquals(model))
        assertEquals(listOf("custom_hey_computer"), loaded.toList())
        assertNull(w.problem)
        assertEquals(url, w.requestedUrl)
        assertTrue("Home Assistant is told the word changed", changes.last())
        assertEquals("nothing is left but the model", listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
        // Another instance (the app started again) has the same word.
        assertEquals(word, words().word)
    }

    @Test fun theDownloadReportsItsProgress() {
        serve()
        hold = true
        val seen = CopyOnWriteArrayList<CustomProgress>()
        val w = words()
        w.onChanged = { w.progress?.let { seen += it } }
        w.add(url)
        val until = System.currentTimeMillis() + 5_000
        while (w.progress?.done?.let { it > 0 } != true && System.currentTimeMillis() < until) Thread.sleep(5)
        val mid = w.progress!!
        assertEquals(CustomProgress.Stage.Model, mid.stage)
        assertEquals(model.size.toLong(), mid.total)
        assertTrue(mid.fraction!! > 0f && mid.fraction!! < 1f)
        assertEquals(url, w.requestedUrl)
        assertNull("the old word is untouched until it is checked", w.word)
        gate.countDown()
        idle(w)
        assertEquals(CustomProgress.Stage.Manifest, seen.first().stage)
        assertTrue(seen.any { it.stage == CustomProgress.Stage.Checking })
        assertNull(w.progress)
        assertEquals("custom_hey_computer", w.word?.model?.id)
    }

    @Test fun aFailedTryLeavesTheWordAsItWasAndSaysWhy() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val before = w.word!!
        val bad = "http://homeassistant.local:8123/local/words/other.json"
        w.add(bad)
        idle(w)
        assertEquals(before, w.word)
        assertTrue(w.modelFile(before).isFile)
        val p = w.problem!!
        assertEquals(bad, p.url)
        assertEquals(CustomFailure.Download(ModelFailure.Http(404)), p.failure)
        assertEquals("the failed address is shown, so it can be tried again", bad, w.requestedUrl)
        assertFalse("a failure isn't a changed word", changes.last())
        // A good one afterwards clears it.
        w.add(url)
        idle(w)
        assertNull(w.problem)
    }

    @Test fun aManifestItCantUseIsReportedBeforeAnythingIsDownloaded() {
        serve(MANIFEST.replace("\"version\": 2", "\"version\": 1"))
        val w = words()
        w.add(url)
        idle(w)
        assertEquals(CustomFailure.Manifest(ManifestProblem.Unsupported), w.problem!!.failure)
        assertNull(w.word)
        assertTrue(dir.list().isNullOrEmpty())
    }

    @Test fun anAddressThatIsNotWebIsRefused() {
        val w = words()
        w.add("ftp://example.org/x.json")
        idle(w)
        assertEquals(CustomFailure.Manifest(ManifestProblem.Address), w.problem!!.failure)
        w.add("not a url")
        idle(w)
        assertEquals(CustomFailure.Manifest(ManifestProblem.Address), w.problem!!.failure)
    }

    @Test fun aFileTensorFlowLiteRefusesIsNotKept() {
        serve()
        notAModel = true
        val w = words()
        w.add(url)
        idle(w)
        assertEquals(CustomFailure.NotAModel, w.problem!!.failure)
        assertNull(w.word)
        assertTrue("no model, no part file", dir.list().isNullOrEmpty())
    }

    @Test fun aServerThatCantBeReachedIsOffline() {
        val w = CustomWords(dir, prefs, fetch = { throw java.net.UnknownHostException("homeassistant.local") }, validate = { _, _ -> })
        w.add(url)
        idle(w)
        assertEquals(CustomFailure.Download(ModelFailure.Offline), w.problem!!.failure)
    }

    @Test fun aModelBiggerThanEightMegabytesIsNotTaken() {
        serve(bytes = ByteArray(ModelFetcher.MAX_BYTES.toInt() + 1))
        val w = words()
        w.add(url)
        idle(w)
        assertEquals(CustomFailure.Download(ModelFailure.CheckFailed), w.problem!!.failure)
        assertTrue(dir.list().isNullOrEmpty())
    }

    @Test fun anotherModelUnderAnotherPhraseReplacesTheFirstAndItsFile() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        serve(MANIFEST.replace("Hey Computer", "Hallo Welt"), ByteArray(50_000) { 7 })
        w.add(url)
        idle(w)
        assertEquals("custom_hallo_welt", w.word!!.model.id)
        assertEquals(listOf("custom_hallo_welt.tflite"), dir.list()!!.toList())
    }

    @Test fun removingDeletesTheWordAndItsModel() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val file = w.modelFile(w.word!!)
        w.remove()
        assertNull(w.word)
        assertFalse(file.exists())
        assertEquals("", w.requestedUrl)
        assertTrue(changes.last())
        // An empty address does the same.
        w.add(url); idle(w)
        w.add("  ")
        assertNull(w.word)
    }

    @Test fun removingWhileItDownloadsStopsIt() {
        serve()
        hold = true
        val w = words()
        w.add(url)
        val until = System.currentTimeMillis() + 5_000
        while (w.progress?.done?.let { it > 0 } != true && System.currentTimeMillis() < until) Thread.sleep(5)
        w.remove()
        gate.countDown()
        Thread.sleep(300)
        assertNull(w.word)
        assertNull(w.progress)
        assertNull(w.problem)
        assertTrue(dir.list().isNullOrEmpty())
    }

    @Test fun aSecondAddReplacesOneThatIsRunning() {
        serve()
        hold = true
        val w = words()
        w.add(url)
        val until = System.currentTimeMillis() + 5_000
        while (w.progress?.done?.let { it > 0 } != true && System.currentTimeMillis() < until) Thread.sleep(5)
        val other = "http://homeassistant.local:8123/local/words/nothing.json"
        w.add(other)
        gate.countDown()
        idle(w)
        assertEquals("the first try is gone, only the second's failure remains", other, w.problem!!.url)
        assertNull(w.word)
    }

    @Test fun aDamagedFileIsNotLoadedByTheEngine() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val engine = VoiceEngine(
            RuntimeEnvironment.getApplication(), VoiceConfig(modelsDir = Files.createTempDirectory("models").toFile(), customWords = w),
            "custom_hey_computer", onActiveWordChanged = {},
        )
        // Changed after it was confirmed: its hash no longer matches, so TensorFlow Lite never sees it.
        w.modelFile(w.word!!).appendBytes(byteArrayOf(1))
        engine.start(muted = true)
        val until = System.currentTimeMillis() + 5_000
        while (engine.readiness !is VoiceReadiness.ModelFailed && System.currentTimeMillis() < until) Thread.sleep(10)
        val state = engine.readiness
        engine.stop()
        assertTrue(state.toString(), state is VoiceReadiness.ModelFailed && state.failure == ModelFailure.CheckFailed)
    }

    @Test fun aModelThatIsGoneIsMissing() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val engine = VoiceEngine(
            RuntimeEnvironment.getApplication(), VoiceConfig(modelsDir = Files.createTempDirectory("models").toFile(), customWords = w),
            "custom_hey_computer", onActiveWordChanged = {},
        )
        w.modelFile(w.word!!).delete()
        engine.start(muted = true)
        val until = System.currentTimeMillis() + 5_000
        while (engine.readiness !is VoiceReadiness.ModelFailed && System.currentTimeMillis() < until) Thread.sleep(10)
        val state = engine.readiness
        engine.stop()
        assertTrue(state.toString(), state is VoiceReadiness.ModelFailed && state.failure == ModelFailure.Missing)
    }
}

/** The word in Home Assistant's select, and what picking it does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomWordCatalogTest {
    private val dir: File = Files.createTempDirectory("models").toFile()
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("catalog-test-${System.nanoTime()}", 0)
    private val words = CustomWords(File(dir, "custom"), prefs)
    private val stored = ArrayList<String>()
    private val word = CustomWord("https://example.org/w.json", MicroModel("custom_hey_computer", "Hey Computer", "ab".repeat(32), 0.9f, 5), listOf("de"))

    private fun engine(initial: String = "hey_jarvis") = VoiceEngine(
        RuntimeEnvironment.getApplication(), VoiceConfig(modelsDir = dir, customWords = words), initial, onActiveWordChanged = { stored += it },
    ) { error("not loaded") }

    @Test fun theWordIsOfferedAfterTheOfficialOnesWithItsLanguages() {
        prefs.edit().putString(CustomWords.KEY, word.toJson()).commit()
        val offered = engine().available()
        assertEquals(listOf("okay_nabu", "hey_jarvis", "alexa", "hey_mycroft", "custom_hey_computer"), offered.map { it.id })
        assertEquals("Hey Computer", offered.last().wakeWord)
        assertEquals(listOf("de"), offered.last().trainedLanguages)
    }

    @Test fun withNoWordThereIsNothingExtra() {
        assertEquals(4, engine().available().size)
    }

    @Test fun homeAssistantCanPickItAndItIsStored() {
        prefs.edit().putString(CustomWords.KEY, word.toJson()).commit()
        val e = engine()
        e.setActive(listOf("custom_hey_computer"))
        assertEquals(listOf("custom_hey_computer"), stored)
        assertEquals(listOf("custom_hey_computer"), e.activeIds())
    }

    @Test fun anIdNobodyAddedIsStillIgnored() {
        val e = engine()
        e.setActive(listOf("custom_hey_computer"))
        assertTrue(stored.isEmpty())
    }

    @Test fun anOpenWakeWordFileWithTheSameIdIsNotOfferedTwice() {
        prefs.edit().putString(CustomWords.KEY, word.toJson()).commit()
        File(dir, "custom_hey_computer.tflite").writeText("x")
        assertEquals(1, engine().available().count { it.id == "custom_hey_computer" })
    }

    @Test fun theStoredIdIsTheCustomWordNotAnOpenWakeWordFile() {
        assertTrue(WakeWords.parse("custom_hey_computer", word) is WakeWord.Custom)
        assertTrue("without its record it can only be a file", WakeWords.parse("custom_hey_computer") is WakeWord.Legacy)
        assertEquals("Hey Computer", WakeWords.parse("custom_hey_computer", word)!!.phrase)
        assertTrue(WakeWords.parse("hey_jarvis", word) is WakeWord.Micro)
    }
}
