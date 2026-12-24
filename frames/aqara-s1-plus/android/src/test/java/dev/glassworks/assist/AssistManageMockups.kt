/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.app.Application
import com.sun.net.httpserver.HttpServer
import dev.glassworks.device.UrlPlayer
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.WakeWordInfo
import dev.glassworks.manage.ManageFixture
import dev.glassworks.manage.paneRow
import dev.glassworks.pane.PaneContext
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
import org.junit.Assume.assumeTrue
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
 * The Manage page's Voice page with the custom wake word (#2528): nothing added, a download halfway, a failed try, a
 * word on the panel, and the person's own sounds (#3590). HTML files to render at 390 px and desktop width, from the real server. Illustrative values only.
 * Skipped unless asked:
 *   ./gradlew :kiosk:testDebugUnitTest --tests '*AssistManageMockups*' -Ps1MockupDir=<dir>
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AssistManageMockups {
    private val app = RuntimeEnvironment.getApplication()
    private val gate = CountDownLatch(1)

    @Test fun mockups() {
        val dir = System.getProperty("s1.mockupDir")
        assumeTrue("set -Ps1MockupDir=<dir> to write the mock-ups", dir != null)
        val out = File(dir!!, "manage-assist-custom-word").apply { mkdirs() }
        val prefs = PanePrefs(app).voice
        val file = PanePrefs(app).paneFile("assist")
        prefs.wakeWord = "hey_jarvis"
        file.edit().remove(CustomWords.KEY).commit()
        File(VoiceConfig.defaultModelsDir(app), "custom").deleteRecursively()
        val model = ByteArray(64_000) { (it * 7).toByte() }
        val manifest = """{"type":"micro","wake_word":"Hey Computer","model":"hey_computer.tflite","trained_languages":["de","en"],"version":2,
            "micro":{"probability_cutoff":0.93,"sliding_window_size":7,"feature_step_size":10}}"""
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/hey_computer.json") { ex -> val b = manifest.toByteArray(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) } }
            createContext("/my_wake_beep.wav") { ex -> val b = ChimeSound(16_000, ByteArray(12_800)).toWav(); ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) } }
            createContext("/hey_computer.tflite") { ex ->
                ex.sendResponseHeaders(200, model.size.toLong())
                ex.responseBody.use { o ->
                    o.write(model, 0, 28_000); o.flush()
                    gate.await(20, TimeUnit.SECONDS)
                    o.write(model, 28_000, model.size - 28_000)
                }
            }
            start()
        }
        val pane = AssistPane(
            ctx = PaneContext(
                app, PanePrefs(app)::paneFile,
                DeviceIdentity(
                    name = "test", friendlyName = "Test", macAddress = "02:00:00:00:00:01", esphomeVersion = "x",
                    compilationTime = "x", manufacturer = "x", model = "x", voiceFeatures = 0,
                ),
                publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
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
            createInput = { _, _, _ -> Idle },
        )
        try {
            pane.start()
            val def = AssistDefinition(file)
            val f = ManageFixture()
            f.statusFn = { def.settings(pane).single().let { sec -> f.status.copy(panes = listOf(paneRow("assist", sec)), sections = listOf(sec)) } }
            val admin = f.Browser().also { it.signInWithHa() }
            File(out, "1-nothing-added.html").writeBytes(admin.get("/assist").body)

            val url = "http://127.0.0.1:${server.address.port}/hey_computer.json"
            admin.post("/settings", mapOf("csrf" to admin.csrf(), "section" to "assist", "key" to "custom-word/custom-word-address", "value" to url))
            val until = System.currentTimeMillis() + 10_000
            while ((pane.customWords.progress?.done ?: 0) == 0L && System.currentTimeMillis() < until) Thread.sleep(10)
            File(out, "2-downloading.html").writeBytes(admin.get("/assist").body)
            gate.countDown()
            while (pane.customWords.progress != null && System.currentTimeMillis() < until) Thread.sleep(10)
            // A JVM can't load a TensorFlow Lite model, so this one ends in a failed check: the failure's page.
            File(out, "3-failed.html").writeBytes(admin.get("/assist").body)

            // A word on the panel, as the library leaves one.
            pane.customWords.remove()
            val bytes = ByteArray(65_536) { it.toByte() }
            val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val word = CustomWord("http://homeassistant.local:8123/local/hey_computer.json", MicroModel("custom_hey_computer", "Hey Computer", sha, 0.93f, 7), listOf("de", "en"))
            pane.customWords.modelFile(word).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
            file.edit().putString(CustomWords.KEY, word.toJson()).commit()
            prefs.wakeWord = word.model.id
            File(out, "4-added.html").writeBytes(admin.get("/assist").body)

            // A sound of the person's own (#3590): the wake sound added, the timer's address a page and not a sound.
            admin.post("/settings", mapOf("csrf" to admin.csrf(), "section" to "assist", "key" to "sounds/wake-sound-address", "value" to url.replace("hey_computer.json", "my_wake_beep.wav")))
            admin.post("/settings", mapOf("csrf" to admin.csrf(), "section" to "assist", "key" to "sounds/timer-sound-address", "value" to url))
            check(pane.wakeSound.sound != null && pane.timerSound.problem != null) { "${pane.wakeSound.line()} ${pane.timerSound.line()}" }
            File(out, "5-own-sounds.html").writeBytes(admin.get("/assist").body)
        } finally {
            gate.countDown()
            pane.stop()
            server.stop(0)
            file.edit().remove(CustomWords.KEY).commit()
            File(VoiceConfig.defaultModelsDir(app), "custom").deleteRecursively()
            pane.wakeSound.set("")
            pane.timerSound.set("")
        }
    }

    private object Idle : VoiceInput {
        override var controller: VoiceAssistantController? = null
        override var threshold = 0.5f
        override var onError: ((String) -> Unit)? = null
        override var readiness: VoiceReadiness = VoiceReadiness.Ready
        override var onReadiness: ((VoiceReadiness) -> Unit)? = null
        override fun retryNow() {}
        override fun start(muted: Boolean) {}
        override fun stop() {}
        override fun setMuted(m: Boolean) {}
        override fun setGain(g: Float) {}
        override fun available() = WakeWords.MICRO.map { WakeWordInfo(it.id, it.phrase) }
        override fun activeIds() = emptyList<String>()
        override fun setActive(ids: List<String>) {}
    }
}
