package dev.glassworks.voice

import android.app.Application
import android.content.SharedPreferences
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
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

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
        assertEquals(ManifestProblem.Credentials, refused(MANIFEST.replace("hey_computer.tflite", "hey_computer.tflite?access_token=abc")))
        assertEquals(ManifestProblem.Credentials, refused(MANIFEST.replace("hey_computer.tflite", "http://me:pw@example.org/x.tflite")))
        assertEquals(ManifestProblem.Cutoff, refused(MANIFEST.replace("0.93", "0")))
        assertEquals(ManifestProblem.Cutoff, refused(MANIFEST.replace("0.93", "1.5")))
        assertEquals(ManifestProblem.Cutoff, refused(MANIFEST.replace("\"probability_cutoff\": 0.93,", "")))
        assertEquals(ManifestProblem.Window, refused(MANIFEST.replace("\"sliding_window_size\": 7", "\"sliding_window_size\": 0")))
        assertEquals(ManifestProblem.Window, refused(MANIFEST.replace("\"sliding_window_size\": 7", "\"sliding_window_size\": 99")))
    }

    @Test fun versionStepAndWindowMustBeWholeNumbers() {
        assertEquals(ManifestProblem.Unsupported, refused(MANIFEST.replace("\"version\": 2", "\"version\": 2.5")))
        assertEquals(ManifestProblem.Unsupported, refused(MANIFEST.replace("\"feature_step_size\": 10", "\"feature_step_size\": 10.5")))
        assertEquals(ManifestProblem.Window, refused(MANIFEST.replace("\"sliding_window_size\": 7", "\"sliding_window_size\": 7.5")))
        assertEquals(7, parse(MANIFEST.replace("\"sliding_window_size\": 7", "\"sliding_window_size\": 7.0")).window)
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
        // A manifest's bounds hold for a stored word too: a damaged window would size the detector's buffer.
        for (bad in listOf(w.model.copy(window = 0), w.model.copy(window = 51), w.model.copy(window = 2_000_000_000), w.model.copy(cutoff = -0.1f), w.model.copy(cutoff = 0f), w.model.copy(cutoff = 1.5f))) {
            assertNull(bad.toString(), CustomWord.fromJson(w.copy(model = bad).toJson()))
        }
        // The id names the model file: only the one its phrase makes is taken, so a damaged one can't leave custom/.
        assertNull(CustomWord.fromJson(w.copy(model = w.model.copy(id = "../x")).toJson()))
        assertNull(CustomWord.fromJson(w.copy(model = w.model.copy(id = "custom_other")).toJson()))
    }
}

/** Adding and removing the custom word: what is saved, what is shown meanwhile, and what a failure leaves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomWordsTest {
    private val dir: File = Files.createTempDirectory("custom").toFile()
    private val prefs = SavingCanFail(RuntimeEnvironment.getApplication().getSharedPreferences("custom-test-${System.nanoTime()}", 0))
    private val model = ByteArray(40_000) { (it * 31).toByte() }
    /** The size the server says for a body: its own by default. */
    private var says: (ByteArray) -> Long = { it.size.toLong() }
    /** Where an address's answer comes from after a redirect: the address itself by default. */
    private val moved = HashMap<String, String>()
    private val files = HashMap<String, ByteArray>()
    private val gate = CountDownLatch(1)
    private var hold = false
    private val loaded = CopyOnWriteArrayList<String>()
    private var notAModel = false

    /** A rename the file system refuses: of a model moved aside back into place, while set. */
    @Volatile private var putBackFails = false

    /** A model moved aside that can't be read (an I/O error), while set. */
    @Volatile private var asideUnreadable = false

    /** Bytes the model in place becomes right after it's next hashed: a failed same-phrase commit landing then. */
    @Volatile private var modelChangesAfterHash: ByteArray? = null

    private fun words() = CustomWords(
        dir, prefs,
        fetch = { asked: URL, _: Attempt ->
            val url = URL(moved[asked.toString()] ?: asked.toString())
            val body = files[url.toString()] ?: throw dev.glassworks.voice.HttpStatusException(404)
            // A slow server: holds the model's bytes until the test lets go, so progress can be seen.
            val stream = if (hold && url.path.endsWith(".tflite")) object : ByteArrayInputStream(body) {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (pos > 0) gate.await(5, TimeUnit.SECONDS)
                    return super.read(b, off, minOf(len, 10_000))
                }
            } else ByteArrayInputStream(body)
            Fetch(stream, says(body), url)
        },
        validate = { f, m -> loaded += m.id; if (notAModel) throw IllegalArgumentException("input [1, 3]") },
        rename = { from, to -> !(putBackFails && from.name.endsWith(".old")) && from.renameTo(to) },
        hash = { f ->
            if (asideUnreadable && f.name.endsWith(".old")) throw IOException("I/O error")
            ModelFetcher.sha256(f).also { modelChangesAfterHash?.takeIf { f.name.endsWith(".tflite") }?.let { b -> modelChangesAfterHash = null; f.writeBytes(b) } }
        },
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

    @Test fun anAddressThatGivesAwayASecretIsRefused() {
        // Plain http on the home network is fine; a password, or a token over plain http, isn't sent (#3217 review).
        val w = words()
        for (bad in listOf("http://me:pw@homeassistant.local:8123/local/w.json", "https://me@example.org/w.json",
            "http://homeassistant.local:8123/local/w.json?token=abc", "http://homeassistant.local:8123/local/w.json?api_key=abc",
            "http://homeassistant.local:8123/local/w.json?accessToken=abc", "http://homeassistant.local:8123/local/w.json?X-Amz-Signature=abc",
            "http://homeassistant.local:8123/local/w.json?%74oken=abc", "http://homeassistant.local:8123/local/w.json?authorization=Bearer%20abc",
            "http://homeassistant.local:8123/local/w.json?authentication=abc", "http://homeassistant.local:8123/local/w.json?oauth=abc",
            "http://homeassistant.local:8123/local/w.json?bearer=abc", "http://homeassistant.local:8123/local/w.json?session_id=abc",
            "http://homeassistant.local:8123/local/w.json?sessionid=abc", "http://homeassistant.local:8123/local/w.json?passphrase=abc",
            "http://homeassistant.local:8123/local/w.json?credentials=abc", "http://homeassistant.local:8123/local/w.json?jwt=abc")) {
            w.add(bad)
            idle(w)
            assertEquals(bad, CustomFailure.Manifest(ManifestProblem.Credentials), w.problem!!.failure)
        }
        // A name with a secret's letters inside another word is no secret.
        w.add("http://homeassistant.local:8123/local/w.json?monkey=1&design=2&author=x")
        idle(w)
        assertEquals(CustomFailure.Download(ModelFailure.Http(404)), w.problem!!.failure)
        // Over https a token in the query goes ahead (here to a 404).
        w.add("https://example.org/w.json?token=abc")
        idle(w)
        assertEquals(CustomFailure.Download(ModelFailure.Http(404)), w.problem!!.failure)
    }

    @Test fun aNewCutoffOrWindowIsAnotherVersionOfTheWord() {
        // The same model bytes under a manifest with another cutoff or window: the engine loads the word again (#3217 review).
        val w = CustomWord(url, MicroModel("custom_hey_computer", "Hey Computer", "ab".repeat(32), 0.9f, 5))
        val v = versionOfWord(WakeWord.Custom(w))
        assertTrue(v != versionOfWord(WakeWord.Custom(w.copy(model = w.model.copy(cutoff = 0.95f)))))
        assertTrue(v != versionOfWord(WakeWord.Custom(w.copy(model = w.model.copy(window = 7)))))
        assertEquals(v, versionOfWord(WakeWord.Custom(w.copy())))
    }

    @Test fun theEngineLoadsTheWordAgainForANewCutoffOrWindow() {
        val words = CustomWords(dir, prefs)
        val word = CustomWord(url, MicroModel("custom_hey_computer", "Hey Computer", "ab".repeat(32), 0.9f, 5))
        prefs.edit().putString(CustomWords.KEY, word.toJson()).commit()
        val loads = java.util.concurrent.atomic.AtomicInteger()
        val engine = VoiceEngine(
            RuntimeEnvironment.getApplication(), VoiceConfig(modelsDir = Files.createTempDirectory("models").toFile(), customWords = words),
            "custom_hey_computer", onActiveWordChanged = {},
        ) { loads.incrementAndGet(); object : WakeDetector { override fun process(frame: ShortArray) = 0f; override fun close() {} } }
        fun loaded(n: Int): Boolean {
            val until = System.currentTimeMillis() + 3_000
            while (loads.get() < n && System.currentTimeMillis() < until) Thread.sleep(10)
            return loads.get() >= n
        }
        try {
            engine.start(muted = true)
            assertTrue(loaded(1))
            // The same model under a manifest with another window: the pane asks the engine to retry, and it loads again.
            prefs.edit().putString(CustomWords.KEY, word.copy(model = word.model.copy(window = 7)).toJson()).commit()
            engine.retryNow()
            assertTrue("loaded again with the new window", loaded(2))
        } finally {
            engine.stop()
        }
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
        val w = CustomWords(dir, prefs, fetch = { _, _ -> throw java.net.UnknownHostException("homeassistant.local") }, validate = { _, _ -> })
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

    @Test fun aModelsSizeIsCountedNotTakenFromTheServer() {
        // No size, then a size smaller than what comes: the cap holds on the bytes themselves.
        for (said in listOf(-1L, 100L)) {
            serve(bytes = ByteArray(ModelFetcher.MAX_BYTES.toInt() + 1))
            says = { said }
            val w = words()
            w.add(url)
            idle(w)
            assertEquals("said $said", CustomFailure.Download(ModelFailure.CheckFailed), w.problem!!.failure)
            assertTrue("said $said", dir.list().isNullOrEmpty())
        }
    }

    @Test fun aManifestOverItsCapIsRefused() {
        serve(MANIFEST + " ".repeat(CustomWords.MAX_MANIFEST_BYTES))
        val w = words()
        w.add(url)
        idle(w)
        assertEquals(CustomFailure.Manifest(ManifestProblem.NotJson), w.problem!!.failure)
    }

    @Test fun aRelativeModelIsFoundNextToWhereTheManifestEndedUp() {
        val there = "http://homeassistant.local:8123/moved/hey_computer.json"
        moved[url] = there
        files[there] = MANIFEST.toByteArray()
        files["http://homeassistant.local:8123/moved/hey_computer.tflite"] = model
        val w = words()
        w.add(url)
        idle(w)
        assertNull(w.problem)
        assertEquals("the address added is the one kept", url, w.word!!.url)
    }

    @Test fun aReplacementThatFailsItsCheckLeavesTheFirst() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val before = w.word!!
        serve(MANIFEST.replace("Hey Computer", "Hallo Welt"), ByteArray(50_000) { 7 })
        notAModel = true
        w.add(url)
        idle(w)
        assertEquals(CustomFailure.NotAModel, w.problem!!.failure)
        assertEquals(before, w.word)
        assertTrue(w.modelFile(before).readBytes().contentEquals(model))
        assertEquals(listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
    }

    @Test fun theSamePhraseAgainReplacesItsModel() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val other = ByteArray(50_000) { 7 }
        serve(bytes = other)
        w.add(url)
        idle(w)
        assertEquals(sha(other), w.word!!.model.sha256)
        assertTrue(w.modelFile(w.word!!).readBytes().contentEquals(other))
        assertEquals(listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
        assertTrue("another model under the same id is a changed word", changes.last())
    }

    @Test fun theSamePhraseAgainThatCantBeSavedKeepsTheFirstModel() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val before = w.word!!
        serve(bytes = ByteArray(50_000) { 7 })
        prefs.failing = true
        w.add(url)
        idle(w)
        assertEquals(CustomFailure.Download(ModelFailure.Storage), w.problem!!.failure)
        assertEquals("the record still says the first model", before, w.word)
        assertTrue("and the first model is still its file", w.modelFile(before).readBytes().contentEquals(model))
        assertEquals(listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
    }

    @Test fun stoppingClosesTheDownloadThatIsWaiting() {
        val reading = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val worker = AtomicReference<Thread>()
        val w = CustomWords(dir, prefs, fetch = { u, _ ->
            if (u.path.endsWith(".json")) {
                worker.set(Thread.currentThread())
                Fetch(ByteArrayInputStream(MANIFEST.toByteArray()), -1, u)
            } else {
                // A server that sends nothing more: only closing the connection ends the read.
                Fetch(object : java.io.InputStream() {
                    override fun read(): Int {
                        reading.countDown()
                        throw IOException(if (closed.await(10, TimeUnit.SECONDS)) "Socket closed" else "timed out")
                    }
                }, -1, u) { closed.countDown() }
            }
        }, validate = { _, _ -> })
        w.add(url)
        assertTrue("the download starts reading", reading.await(5, TimeUnit.SECONDS))
        w.remove()
        assertTrue("the connection is closed at once", closed.await(1, TimeUnit.SECONDS))
        val thread = worker.get()!!
        thread.join(5_000)
        assertFalse("the worker exits", thread.isAlive)
        assertNull(w.progress)
        assertNull("a stopped try isn't a failure", w.problem)
    }

    @Test fun stoppingBeforeTheModelOpensFetchesNothing() {
        val stopped = CountDownLatch(1)
        val modelFetched = AtomicBoolean(false)
        val worker = AtomicReference<Thread>()
        lateinit var w: CustomWords
        w = CustomWords(dir, prefs, fetch = { u, _ ->
            if (u.path.endsWith(".json")) {
                worker.set(Thread.currentThread())
                Fetch(ByteArrayInputStream(MANIFEST.toByteArray()), -1, u)
            } else {
                modelFetched.set(true)
                throw IOException("model must not be fetched after remove")
            }
        }, validate = { _, _ -> })
        // download publishes Stage.Model before opened checks ensureCurrent: removing there skips the fetch.
        w.onChanged = {
            if (w.progress?.stage == CustomProgress.Stage.Model) {
                w.remove()
                stopped.countDown()
            }
        }
        w.add(url)
        assertTrue("Stage.Model was published and stopped", stopped.await(5, TimeUnit.SECONDS))
        val thread = worker.get()!!
        thread.join(5_000)
        assertFalse("the worker exits", thread.isAlive)
        assertFalse("the model is never fetched", modelFetched.get())
        assertNull(w.progress)
        assertNull("a stopped try isn't a failure", w.problem)
    }

    @Test fun stoppingLetsGoOfAConnectionStillConnecting() {
        // A server that never finishes connecting: a remove, or another add, lets go of it at once, not after the timeout.
        for (stop in listOf<(CustomWords) -> Unit>({ it.remove() }, { it.add("http://homeassistant.local:8123/local/words/other.json") })) {
            val released = CountDownLatch(1)
            val first = AtomicBoolean(true)
            val w = CustomWords(dir, prefs, fetch = { u, a ->
                if (!first.getAndSet(false)) throw dev.glassworks.voice.HttpStatusException(404)
                a.hold { released.countDown() }
                if (released.await(10, TimeUnit.SECONDS)) throw java.net.SocketException("Socket closed") else throw java.net.SocketTimeoutException("connect timed out")
            }, validate = { _, _ -> })
            w.add(url)
            val until = System.currentTimeMillis() + 2_000
            while (first.get() && System.currentTimeMillis() < until) Thread.sleep(5)
            stop(w)
            assertTrue("the connection is let go of at once", released.await(1, TimeUnit.SECONDS))
            idle(w)
            assertTrue("the stopped try leaves no problem of its own", w.problem == null || w.problem!!.url != url)
        }
    }

    @Test fun anErrorEndsTheTryToo() {
        // Not only exceptions: a method an old Android lacks throws an Error, and the page must stop waiting.
        val w = CustomWords(dir, prefs, fetch = { _, _ -> throw NoSuchMethodError("getContentLengthLong") }, validate = { _, _ -> })
        w.add(url)
        idle(w)
        assertNull(w.progress)
        assertEquals(CustomFailure.Download(ModelFailure.Storage), w.problem!!.failure)
    }

    @Test fun aModelMovedAsideIsStillTheWordsUntilAnotherIsSaved() {
        // Killed between moving the model aside and saving the new record: the record still names the first model, and its
        // only copy is the .old, as old as the model itself. The next add puts it back, even one that fails (offline).
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val word = w.word!!
        val aside = File(dir, "killed.old")
        assertTrue(w.modelFile(word).renameTo(aside))
        aside.setLastModified(System.currentTimeMillis() - 3_600_000)
        w.add("http://homeassistant.local:8123/local/words/offline.json")
        idle(w)
        assertEquals(word, w.word)
        assertTrue("the word's model is back", w.modelFile(word).readBytes().contentEquals(model))
        assertEquals(listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
    }

    @Test fun aModelThatCantBePutBackStaysAsideUntilItCanBe() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val before = w.word!!
        serve(bytes = ByteArray(50_000) { 7 })
        prefs.failing = true
        putBackFails = true
        w.add(url)
        idle(w)
        assertEquals(CustomFailure.Download(ModelFailure.Storage), w.problem!!.failure)
        assertEquals("the record still names the first model", before, w.word)
        assertFalse("its file couldn't be put back", w.modelFile(before).readBytes().contentEquals(model))
        val kept = dir.listFiles { f -> f.name.endsWith(".old") }!!.single()
        assertTrue("the first model is kept aside", kept.readBytes().contentEquals(model))
        // Once the file system lets it, the next add puts it back.
        prefs.failing = false
        putBackFails = false
        w.add("http://homeassistant.local:8123/local/words/offline.json")
        idle(w)
        assertTrue(w.modelFile(before).readBytes().contentEquals(model))
        assertEquals(listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
    }

    @Test fun aModelAsideThatCantBeReadIsKept() {
        // Unread, it may be the word's only copy: it stays until it can be checked, then goes back.
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val word = w.word!!
        val aside = File(dir, "killed.old")
        assertTrue(w.modelFile(word).renameTo(aside))
        asideUnreadable = true
        w.add("http://homeassistant.local:8123/local/words/offline.json")
        idle(w)
        assertTrue("kept while it can't be read", aside.isFile)
        asideUnreadable = false
        w.add("http://homeassistant.local:8123/local/words/offline.json")
        idle(w)
        assertTrue(w.modelFile(word).readBytes().contentEquals(model))
        assertEquals(listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
    }

    @Test fun aCopyAsideIsntDeletedForAModelThatChangedAfterItWasHashed() {
        // A copy of the word's model aside, and the model in place good when first hashed. A same-phrase commit that failed
        // then leaves the new download in place under the same record: the copy is the word's only good model, and goes
        // back, not away (#3217 review).
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val word = w.word!!
        w.modelFile(word).copyTo(File(dir, "copy.old"))
        modelChangesAfterHash = ByteArray(50_000) { 7 }
        w.recover()
        assertTrue("the word's model is back in place", w.modelFile(word).readBytes().contentEquals(model))
        assertEquals(listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
    }

    @Test fun ofTwoModelsAsideTheWordsGoesBackAndTheOtherGoes() {
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val word = w.word!!
        assertTrue(w.modelFile(word).renameTo(File(dir, "a.old")))
        File(dir, "b.old").writeBytes(ByteArray(50_000) { 7 })
        w.add("http://homeassistant.local:8123/local/words/offline.json")
        idle(w)
        assertTrue(w.modelFile(word).readBytes().contentEquals(model))
        assertEquals(listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
    }

    @Test fun theEngineLoadsTheModelAKilledAddLeftAside() {
        // Killed mid-replace, then the panel starts again: the engine puts the word's model back before it loads it.
        serve()
        val w = words()
        w.add(url)
        idle(w)
        val word = w.word!!
        assertTrue(w.modelFile(word).renameTo(File(dir, "killed.old")))
        val engine = VoiceEngine(
            RuntimeEnvironment.getApplication(), VoiceConfig(modelsDir = Files.createTempDirectory("models").toFile(), customWords = w),
            "custom_hey_computer", onActiveWordChanged = {},
        )
        engine.start(muted = true)
        val until = System.currentTimeMillis() + 5_000
        while (!w.modelFile(word).isFile && engine.readiness !is VoiceReadiness.ModelFailed && System.currentTimeMillis() < until) Thread.sleep(10)
        val state = engine.readiness
        engine.stop()
        assertTrue("the model is back", w.modelFile(word).readBytes().contentEquals(model))
        assertFalse(state.toString(), state is VoiceReadiness.ModelFailed && state.failure == ModelFailure.Missing)
    }

    @Test fun anAddSweepsWhatAKilledOneLeft() {
        val old = File(dir, "x.old").apply { writeText("model"); setLastModified(System.currentTimeMillis() - 3_600_000) }
        val part = File(dir, "y.part").apply { writeText("half"); setLastModified(System.currentTimeMillis() - 3_600_000) }
        serve()
        val w = words()
        w.add(url)
        idle(w)
        assertFalse(old.exists())
        assertFalse(part.exists())
        assertEquals(listOf("custom_hey_computer.tflite"), dir.list()!!.toList())
    }

    @Test fun aFailureKeepsOnlyTheHostOfAnAddressInItsMessageAndTheLog() {
        val secret = "http://homeassistant.local:8123/local/words/s3cr3t-path/hey.json?token=abc123"
        val log = java.io.ByteArrayOutputStream()
        val out = System.out
        System.setOut(java.io.PrintStream(log, true))
        try {
            val w = CustomWords(dir, prefs, fetch = { _, _ -> throw IOException("Unable to fetch $secret") }, validate = { _, _ -> })
            w.add(url)
            idle(w)
            val until = System.currentTimeMillis() + 2_000
            while ("failed" !in log.toString() && System.currentTimeMillis() < until) Thread.sleep(10)
            val message = w.problem!!.message
            for (text in listOf(message, log.toString())) {
                assertFalse(text, "s3cr3t-path" in text || "abc123" in text)
                assertTrue(text, "homeassistant.local" in text)
            }
        } finally {
            System.setOut(out)
        }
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

/** Preferences whose saves fail while [failing]: a full disk, for the step after the model is in place. */
private class SavingCanFail(private val prefs: SharedPreferences) : SharedPreferences by prefs {
    @Volatile var failing = false

    override fun edit(): SharedPreferences.Editor {
        val e = prefs.edit()
        return object : SharedPreferences.Editor by e {
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { e.putString(key, value) }
            override fun remove(key: String?): SharedPreferences.Editor = apply { e.remove(key) }
            // As Android's: a commit whose write fails has changed the value in memory already.
            override fun commit(): Boolean = if (failing) { e.apply(); false } else e.commit()
        }
    }
}

/** Following redirects by hand: each address is checked as the first was, and every connection is let go of. */
class CustomFetchTest {
    private val opened = ArrayList<FakeConnection>()
    private val answers = HashMap<String, Triple<Int, Map<String, String>, ByteArray>>()

    private inner class FakeConnection(url: URL) : HttpURLConnection(url) {
        var disconnected = false
        private val answer get() = answers[url.toString()] ?: Triple(404, emptyMap(), ByteArray(0))
        override fun connect() {}
        override fun usingProxy() = false
        override fun disconnect() { disconnected = true }
        override fun getResponseCode() = answer.first
        override fun getHeaderField(name: String?) = answer.second[name]
        override fun getInputStream(): java.io.InputStream = ByteArrayInputStream(answer.third)
    }

    private fun fetch(url: String) = CustomWords.httpFetch(URL(url)) { u -> FakeConnection(u).also { opened += it } }
    private fun refused(url: String) = runCatching { fetch(url) }.exceptionOrNull() as IOException

    @Test fun followsARedirectAndSaysWhereItEnded() {
        answers["http://homeassistant.local:8123/w.json"] = Triple(302, mapOf("Location" to "/moved/w.json"), ByteArray(0))
        answers["http://homeassistant.local:8123/moved/w.json"] = Triple(200, mapOf("Content-Length" to "3"), "abc".toByteArray())
        val got = fetch("http://homeassistant.local:8123/w.json")
        assertEquals("http://homeassistant.local:8123/moved/w.json", got.url.toString())
        assertEquals(3L, got.length)
        assertEquals("abc", got.stream.readBytes().decodeToString())
        assertTrue("the redirect's connection is let go of", opened[0].disconnected)
        assertFalse(opened[1].disconnected)
        got.close()
        assertTrue(opened[1].disconnected)
    }

    @Test fun noSizeIsMinusOne() {
        answers["https://example.org/w.json"] = Triple(200, emptyMap(), "abc".toByteArray())
        assertEquals(-1L, fetch("https://example.org/w.json").length)
        answers["https://example.org/w.json"] = Triple(200, mapOf("Content-Length" to "lots"), "abc".toByteArray())
        assertEquals("a size that isn't a number is none", -1L, fetch("https://example.org/w.json").length)
    }

    @Test fun upToHttpsAndARelativeLocationAreFollowed() {
        answers["http://homeassistant.local:8123/local/w.json"] = Triple(301, mapOf("Location" to "https://homeassistant.local/local/w.json"), ByteArray(0))
        answers["https://homeassistant.local/local/w.json"] = Triple(302, mapOf("Location" to "moved/w.json"), ByteArray(0))
        answers["https://homeassistant.local/local/moved/w.json"] = Triple(200, emptyMap(), "abc".toByteArray())
        assertEquals("https://homeassistant.local/local/moved/w.json", fetch("http://homeassistant.local:8123/local/w.json").url.toString())
    }

    @Test fun stoppingLetsGoOfAConnectionWhileItConnects() {
        // A server that never answers: the connection is held before it connects, so stopping the try disconnects it there.
        val released = CountDownLatch(1)
        val conn = object : HttpURLConnection(URL("https://example.org/w.json")) {
            override fun connect() {}
            override fun usingProxy() = false
            override fun disconnect() { released.countDown() }
            override fun getResponseCode(): Int =
                throw IOException(if (released.await(10, TimeUnit.SECONDS)) "Socket closed" else "connect timed out")
        }
        val attempt = Attempt()
        val ended = CountDownLatch(1)
        val opening = CountDownLatch(1)
        Thread {
            runCatching { CustomWords.httpFetch(URL("https://example.org/w.json"), attempt) { opening.countDown(); conn } }
            ended.countDown()
        }.apply { isDaemon = true; start() }
        assertTrue(opening.await(2, TimeUnit.SECONDS))
        Thread.sleep(50)
        attempt.stop()
        assertTrue("the connect ends at once, not at its timeout", ended.await(2, TimeUnit.SECONDS))
    }

    /** An HTTP client lets go of nothing while it has no connection yet, so that stop has to count once it has one. */
    @Test fun aStopBeforeThereIsAConnectionHoldsForTheOneThatIsOpenedThen() {
        val connecting = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val released = CountDownLatch(1)
        val conn = object : HttpURLConnection(URL("https://example.org/w.json")) {
            override fun connect() {
                if (connected) return
                connecting.countDown()
                assertTrue(stopped.await(10, TimeUnit.SECONDS))
                connected = true
            }
            override fun usingProxy() = false
            override fun disconnect() { if (connected) released.countDown() }
            override fun getResponseCode(): Int {
                connect()
                throw IOException(if (released.await(10, TimeUnit.SECONDS)) "Socket closed" else "Read timed out")
            }
        }
        val attempt = Attempt()
        val ended = java.util.concurrent.CompletableFuture<Throwable?>()
        Thread { ended.complete(runCatching { CustomWords.httpFetch(URL("https://example.org/w.json"), attempt) { conn } }.exceptionOrNull()) }
            .apply { isDaemon = true; start() }
        assertTrue(connecting.await(2, TimeUnit.SECONDS))
        attempt.stop()
        stopped.countDown()
        assertTrue("it ends once connected, not at the read's timeout", ended.get(2, TimeUnit.SECONDS) is java.util.concurrent.CancellationException)
    }

    @Test fun aStoppedTryOpensNothingMore() {
        val attempt = Attempt().apply { stop() }
        answers["https://example.org/w.json"] = Triple(200, emptyMap(), "abc".toByteArray())
        assertTrue(runCatching { CustomWords.httpFetch(URL("https://example.org/w.json"), attempt) { u -> FakeConnection(u).also { opened += it } } }
            .exceptionOrNull() is java.util.concurrent.CancellationException)
        assertTrue("let go of before it connects", opened.single().disconnected)
    }

    @Test fun aRedirectOutOfTheWebOrDownToHttpIsRefused() {
        answers["https://example.org/w.json"] = Triple(301, mapOf("Location" to "file:///sdcard/w.json"), ByteArray(0))
        assertEquals(ModelFailure.Http(301), modelFailureOf(refused("https://example.org/w.json")))
        answers["https://example.org/w.json"] = Triple(307, mapOf("Location" to "http://example.org/w.json"), ByteArray(0))
        assertEquals(ModelFailure.Http(307), modelFailureOf(refused("https://example.org/w.json")))
        answers["https://example.org/w.json"] = Triple(302, emptyMap(), ByteArray(0))
        assertEquals(ModelFailure.Http(302), modelFailureOf(refused("https://example.org/w.json")))
        assertTrue(opened.all { it.disconnected })
    }

    @Test fun aRedirectToAnAddressWithATokenOverHttpIsRefused() {
        answers["http://homeassistant.local:8123/w.json"] = Triple(302, mapOf("Location" to "/w.json?token=abc"), ByteArray(0))
        assertEquals(ModelFailure.Http(302), modelFailureOf(refused("http://homeassistant.local:8123/w.json")))
    }

    @Test fun anEndlessRedirectStops() {
        answers["https://example.org/w.json"] = Triple(302, mapOf("Location" to "/w.json"), ByteArray(0))
        assertEquals(ModelFailure.Http(302), modelFailureOf(refused("https://example.org/w.json")))
        assertEquals(CustomWords.MAX_REDIRECTS + 1, opened.size)
        assertTrue(opened.all { it.disconnected })
    }

    @Test fun anAnswerOtherThanOkIsLetGoOf() {
        assertEquals(ModelFailure.Http(404), modelFailureOf(refused("https://example.org/w.json")))
        assertTrue(opened.single().disconnected)
    }
}
