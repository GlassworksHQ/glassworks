package dev.glassworks.voice

import android.Manifest
import android.app.Application
import android.media.AudioRecord
import dev.glassworks.esphome.Msg
import dev.glassworks.esphome.ProtoMessage
import dev.glassworks.esphome.WakeWordInfo
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord

/** Switching words: what Home Assistant hears while a new word loads, and when it can't. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class VoiceEngineSwitchTest {
    private class Always : WakeDetector {
        @Volatile var closed = false
        val detected = CountDownLatch(1)
        override fun process(frame: ShortArray): Float {
            detected.countDown()
            return 1f
        }
        override fun close() { closed = true }
    }

    private val errors = CopyOnWriteArrayList<String>()
    private val jarvis = Always()
    private val nabu = Always()
    private val nabuGate = CountDownLatch(1)
    private val nabuLoading = CountDownLatch(1)
    private var nabuFails = false
    private lateinit var engine: VoiceEngine

    /** [launch]: by default frames are fed explicitly, without opening Android's recorder; a handoff needs the real one. */
    private fun engine(
        word: String = "hey_jarvis",
        launch: (Microphone) -> Unit = {},
        awaitReader: (Thread) -> Unit = { it.join(Microphone.STOP_WAIT_MS) },
        refractoryMs: Long = 0,
    ): VoiceEngine {
        val dir = Files.createTempDirectory("models").toFile()
        // Wake words require an unmuted engine.
        return VoiceEngine(RuntimeEnvironment.getApplication(), VoiceConfig(modelsDir = dir, refractoryMs = refractoryMs),
            word, onActiveWordChanged = {}, launchMicrophone = launch, awaitMicReader = awaitReader) { word ->
            when (word.id) {
                "hey_jarvis" -> jarvis
                "okay_nabu" -> {
                    nabuLoading.countDown()
                    // Like a real TFLite load, an interrupt (stop() -> shutdownNow) doesn't end it.
                    val until = System.currentTimeMillis() + 5_000
                    while (nabuGate.count > 0 && System.currentTimeMillis() < until) {
                        try { nabuGate.await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) {}
                    }
                    if (nabuFails) throw ModelsMissingException("Downloading the wake word model okay_nabu.tflite failed: offline")
                    nabu
                }
                else -> error("unexpected ${word.id}")
            }
        }.also { e ->
            e.onError = { errors += it }
            engine = e
            e.start(muted = false)
        }
    }

    @Test fun aClaimOutlastsUnmuteAndRetryAndHandsTheRecorderBack() {
        val e = engine()
        e.setMuted(false)
        eventually("mic opens") { e.hasMicrophone }
        assertTrue(e.yieldMicrophone())
        assertTrue(!e.hasMicrophone)
        e.setMuted(true)
        e.setMuted(false)
        e.retryNow()
        e.exec.submit {}.get(5, TimeUnit.SECONDS)
        assertTrue(!e.hasMicrophone)
        e.resumeMicrophone()
        eventually("mic returns") { e.hasMicrophone }
        assertTrue(e.yieldMicrophone())
        e.setMuted(true)
        e.resumeMicrophone()
        e.exec.submit {}.get(5, TimeUnit.SECONDS)
        assertTrue(!e.hasMicrophone)
    }

    @Test fun handoffWaitsForAudioRecordReleaseAndReturnRestartsWakeDetection() = handoff(timeout = false)

    @Test fun aStuckReaderRefusesTheHandoffAndWakeDetectionRecoversWhenItExits() = handoff(timeout = true)

    private fun handoff(timeout: Boolean) {
        val giveUp = CountDownLatch(1)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val reading = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val finishRead = CountDownLatch(1)
        lateinit var original: AudioRecord
        ShadowAudioRecord.setSourceProvider { recorder ->
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(data: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                    if (reading.count > 0) {
                        original = recorder
                        reading.countDown()
                        // Like a driver stuck in read(): an interrupt alone cannot free the device.
                        while (finishRead.count > 0) {
                            try { finishRead.await() } catch (_: InterruptedException) { interrupted.countDown() }
                        }
                    } else if (recorder === original || jarvis.detected.count == 0L) {
                        return try { Thread.sleep(10_000); 0 } catch (_: InterruptedException) { 0 }
                    }
                    return size
                }
            }
        }
        // The stop's wait for the stuck reader ends when the test says, with no clock at all: a slow runner can't let it
        // time out before the handoff is checked still waiting (#3256). The cleanup below releases it whatever happens.
        // Without a timeout, it waits for the reader, which the test lets finish.
        // Started last: it opens the microphone at once, and without the permission it only tries again 5 s later (#3990).
        val e = engine(launch = Microphone::start, awaitReader = { reader -> if (timeout) giveUp.await() else reader.join(10_000) })
        val caller = Executors.newSingleThreadExecutor()
        try {
            e.setMuted(false)
            assertTrue("recording", reading.await(5, TimeUnit.SECONDS))
            val result = caller.submit<Pair<Boolean, Int>> { e.yieldMicrophone() to original.state }
            assertTrue("stop requested", interrupted.await(5, TimeUnit.SECONDS))
            assertFalse(result.isDone)
            assertEquals(AudioRecord.STATE_INITIALIZED, original.state)
            if (timeout) {
                giveUp.countDown()
                assertEquals(false to AudioRecord.STATE_INITIALIZED, result.get(5, TimeUnit.SECONDS))
                assertFalse(e.microphoneReleased)
                finishRead.countDown()
            } else {
                finishRead.countDown()
                assertEquals(true to AudioRecord.STATE_UNINITIALIZED, result.get(5, TimeUnit.SECONDS))
                assertTrue(e.microphoneReleased)
                assertEquals(1L, jarvis.detected.count)
                e.resumeMicrophone()
            }
            assertTrue("a new recorder feeds the wake detector", jarvis.detected.await(5, TimeUnit.SECONDS))
            assertEquals(AudioRecord.STATE_UNINITIALIZED, original.state)
        } finally {
            giveUp.countDown()
            finishRead.countDown()
            caller.shutdownNow()
        }
    }

    @After fun stop() {
        engine.stop()
        ShadowAudioRecord.clearSource()
    }

    @Test fun aFrameArrivingDuringMuteCannotRestartTheCancelledRun() {
        val e = engine()
        eventually("the detector is ready") { e.readiness == VoiceReadiness.Ready }
        e.setMuted(true)
        assertEquals(null, phraseHeard())
    }

    @Test fun aWakeAlreadyDetectedCannotStartAfterCameraMuteAndCancel() {
        val e = engine()
        eventually("the detector is ready") { e.readiness == VoiceReadiness.Ready }
        val detected = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val events = CopyOnWriteArrayList<VoiceEvent>()
        val frame = java.util.concurrent.FutureTask<String?> {
            phraseHeard(emit = { events += it }) {
                detected.countDown()
                assertTrue(proceed.await(5, TimeUnit.SECONDS))
            }
        }
        Thread(frame, "wake-admission-test").start()
        try {
            assertTrue(detected.await(5, TimeUnit.SECONDS))
            val released = CountDownLatch(1)
            e.muteAndAwaitRelease { if (it) released.countDown() }
            e.controller!!.cancel()
            assertTrue(released.await(5, TimeUnit.SECONDS))
        } finally {
            proceed.countDown()
        }
        assertEquals(null, frame.get(5, TimeUnit.SECONDS))
        assertTrue(events.none { it is VoiceEvent.WakeDetected })
        assertEquals(VoiceAssistantController.State.IDLE, e.controller!!.currentState)
        e.setMuted(false)
        assertEquals("Hey Jarvis", phraseHeard())
    }

    @Test fun anEarlierRecorderStillReadingPreventsHandover() {
        val e = engine()
        val entered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val mic = Microphone(1f, allowed = { true }, onError = {}, onFrame = {
            entered.countDown()
            unblock.await(5, TimeUnit.SECONDS)
        })
        mic.start()
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val result = java.util.concurrent.ArrayBlockingQueue<Boolean>(1)
            e.muteAndAwaitRelease { result.offer(it) }
            assertEquals(false, result.poll(5, TimeUnit.SECONDS))
        } finally {
            unblock.countDown()
            mic.stop()
        }
    }

    @Test fun anAdmittedWakeFinishesDispatchBeforeCameraMuteAndCancel() {
        val e = engine()
        eventually("the detector is ready") { e.readiness == VoiceReadiness.Ready }
        val dispatching = CountDownLatch(1)
        val finishWake = CountDownLatch(1)
        val released = CountDownLatch(1)
        val order = CopyOnWriteArrayList<String>()
        val frame = java.util.concurrent.FutureTask<String?> {
            phraseHeard(emit = { event ->
                when (event) {
                    VoiceEvent.WakeDetected -> {
                        order += "run"
                        dispatching.countDown()
                        if (finishWake.await(5, TimeUnit.SECONDS)) order += "wake delivered"
                    }
                    VoiceEvent.Idle -> order += "idle"
                    else -> Unit
                }
            })
        }
        // The two synchronous calls made by AssistPane's camera acquisition. The release callback
        // is on the voice executor. Neither the microphone nor the camera should need the UI looper.
        val acquire = java.util.concurrent.FutureTask<Boolean> {
            e.muteAndAwaitRelease { if (it) released.countDown() }
            order += "muted"
            e.controller!!.cancel()
        }
        val camera = Thread(acquire, "camera-acquire-test").apply { isDaemon = true }
        Thread(frame, "wake-dispatch-test").apply { isDaemon = true; start() }
        try {
            assertTrue(dispatching.await(5, TimeUnit.SECONDS))
            assertEquals(VoiceAssistantController.State.STARTING, e.controller!!.currentState)
            camera.start()
            eventually("camera reached wake admission") { acquire.isDone || camera.state == Thread.State.BLOCKED }
            assertTrue("camera overtook WakeDetected", !acquire.isDone)
        } finally {
            finishWake.countDown()
        }
        assertEquals("Hey Jarvis", frame.get(5, TimeUnit.SECONDS))
        assertFalse("muting ended it already: no sound was sent", acquire.get(5, TimeUnit.SECONDS))
        assertTrue(released.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("run", "wake delivered", "idle", "muted"), order)
        assertEquals(VoiceAssistantController.State.IDLE, e.controller!!.currentState)
    }

    @Test fun theMicrophoneIsNotHandedOverUntilPendingVoiceWorkHasFinished() {
        val e = engine("okay_nabu")
        assertTrue(nabuLoading.await(5, TimeUnit.SECONDS))
        val released = CountDownLatch(1)
        e.muteAndAwaitRelease { if (it) released.countDown() }
        assertEquals(1L, released.count)
        nabuGate.countDown()
        assertTrue(released.await(5, TimeUnit.SECONDS))
    }

    /** One spoken wake word scores in several frames: taken by the app on the first, the rest of it starts no run (#5333). */
    @Test fun theRestOfATakenWakeWordStartsNoRun() {
        val e = engine(refractoryMs = 60_000)
        val sent = CopyOnWriteArrayList<Int>()
        val c = VoiceAssistantController(
            send = { t, _ -> sent += t; true },
            player = object : UrlPlayer {
                override fun play(urls: List<String>, onDone: (Boolean) -> Unit) {}
                override fun stop() {}
            },
            wakeWords = e, emit = {},
        )
        c.onSubscribe(true)
        var asked = 0
        c.wakeWordTaken = { ++asked == 1 }
        e.controller = c
        eventually("heard") { e.onMicFrame(ShortArray(1280)); asked == 1 }
        repeat(20) { e.onMicFrame(ShortArray(1280)) }
        assertEquals(1, asked)
        assertEquals(emptyList<Int>(), sent)
    }

    /** The wake word phrase HA would get for one frame, or null when nothing was sent. */
    private fun phraseHeard(emit: (VoiceEvent) -> Unit = {}, beforeWake: (() -> Unit)? = null): String? {
        val sent = CopyOnWriteArrayList<Pair<Int, ProtoMessage>>()
        val c = VoiceAssistantController(
            send = { t, p -> sent += t to ProtoMessage(p.toByteArray()); true },
            player = object : UrlPlayer {
                override fun play(urls: List<String>, onDone: (Boolean) -> Unit) {}
                override fun stop() {}
            },
            wakeWords = object : WakeWordCatalog {
                override fun available() = emptyList<WakeWordInfo>()
                override fun activeIds() = emptyList<String>()
                override fun setActive(ids: List<String>) {}
            },
            emit = emit,
        )
        c.onSubscribe(true)
        engine.controller = c
        engine.onMicFrame(ShortArray(1280), beforeWake)
        return sent.firstOrNull { it.first == Msg.VOICE_ASSISTANT_REQUEST }?.second?.string(5)
    }

    private fun eventually(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) {
            assertTrue(what, System.currentTimeMillis() < until)
            Thread.sleep(10)
        }
    }

    @Test
    fun whileTheNewWordLoadsTheOldOneStillAnswersAsItself() {
        val e = engine()
        eventually("Hey Jarvis loaded") { phraseHeard() == "Hey Jarvis" }
        e.setActive(listOf("okay_nabu"))
        assertEquals("Hey Jarvis", phraseHeard())
        nabuGate.countDown()
        eventually("Okay Nabu loaded") { phraseHeard() == "Okay Nabu" }
        eventually("the old model is closed") { jarvis.closed }
    }

    /** The overlay's orb reads [VoiceInput.onMicLevel]: each frame streamed to Home Assistant, then 0 when the run ends. */
    @Test
    fun eachStreamedFrameReportsItsLevelAndTheEndReportsZero() {
        val e = engine()
        eventually("Hey Jarvis loaded") { phraseHeard() == "Hey Jarvis" } // the run is starting: frames stream
        val levels = CopyOnWriteArrayList<Float>()
        e.onMicLevel = { levels += it }
        val frame = ShortArray(1280) { (3277 * kotlin.math.sin(2 * Math.PI * 440 * it / 16_000.0)).toInt().toShort() }
        e.onMicFrame(frame)
        assertEquals(listOf(MicLevel.fromRms(MicLevel.rms(frame))), levels.toList())
        assertTrue("about -23 dBFS reads about 0.8", levels.single() in 0.75f..0.85f)
        e.controller!!.cancel()
        e.onMicFrame(ShortArray(1280))
        assertEquals(0f, levels.last())
    }

    /** A level, and the thread that reported it. */
    private data class Level(val value: Float, val thread: String)

    /**
     * Muting or stopping closes the microphone, so no frame brings the level down: the engine reports 0
     * itself (CodeRabbit on #362). The thread tells that reset apart from a silent frame, which also reads 0.
     */
    @Test
    fun mutingOrStoppingTheMicrophoneReportsTheLevelDown() {
        val e = engine()
        eventually("Hey Jarvis loaded") { phraseHeard() == "Hey Jarvis" } // the run is starting: frames stream
        val levels = CopyOnWriteArrayList<Level>()
        e.onMicLevel = { levels += Level(it, Thread.currentThread().name) }
        val loud = ShortArray(1280) { (3277 * kotlin.math.sin(2 * Math.PI * 440 * it / 16_000.0)).toInt().toShort() }
        e.onMicFrame(loud)
        assertTrue("a level above 0", levels.single().value > 0.5f)
        e.setMuted(false)
        e.setMuted(true)
        eventually("muting reports 0 from the engine's thread") { levels.any { it == Level(0f, "voice-main") } }
        e.onMicFrame(loud)
        levels.clear()
        e.stop()
        assertEquals(listOf(Level(0f, Thread.currentThread().name)), levels.toList())
    }

    @Test
    fun aWordThatFailsToLoadStopsTheOldOneAndSaysWhy() {
        nabuFails = true
        val e = engine()
        eventually("Hey Jarvis loaded") { phraseHeard() == "Hey Jarvis" }
        e.setActive(listOf("okay_nabu"))
        nabuGate.countDown()
        eventually("the error is reported") { errors.isNotEmpty() }
        assertEquals(listOf("Downloading the wake word model okay_nabu.tflite failed: offline"), errors)
        assertEquals("no word answers for Okay Nabu", null, phraseHeard())
        assertTrue(jarvis.closed)
        assertEquals("HA's choice stays", listOf("okay_nabu"), e.activeIds())
    }

    @Test
    fun aModelThatFinishesLoadingAfterStopIsClosedNotInstalled() {
        val e = engine("okay_nabu")
        assertTrue("the load started", nabuLoading.await(5, TimeUnit.SECONDS))
        e.stop()
        nabuGate.countDown()
        eventually("the late model is closed") { nabu.closed }
        assertEquals("nothing answers after stop", null, phraseHeard())
    }
}
