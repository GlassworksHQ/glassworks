/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.app.Application
import dev.glassworks.esphome.DeviceIdentity
import dev.glassworks.esphome.SwitchEntity
import dev.glassworks.pane.PaneContext
import dev.glassworks.platform.AppBuild
import dev.glassworks.urlcast.PlayRequest
import dev.glassworks.urlcast.PlaybackState
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/**
 * The FCast receiver in the pane: a sender written from the protocol, on loopback, casts to a real receiver, and the
 * player (a fake engine behind the real controller) plays it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class FcastSourceTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val loopback = InetAddress.getLoopbackAddress()

    // The controller's own thread, as the main thread is on the panel.
    private val mainThread = Executors.newSingleThreadExecutor { r -> Thread(r, "test-main").apply { isDaemon = true } }
    private val main: (() -> Unit) -> Unit = { b -> mainThread.execute(b) }
    private fun <T> onMain(block: () -> T): T = mainThread.submit(block).get()

    private val engine = FakeEngine()
    private val hub = VideoHub()
    private val c = VideoController(engine, hub, Outputs(), main, schedule = { _, _ -> {} })
    private val source = FcastSource(app, { "Kitchen panel" }, "1.0", { c.cast }, {}, announce = false, port = 0, bind = loopback)
    private val open = ArrayList<Sender>()

    @After fun tearDown() {
        open.forEach { it.close() }
        source.stop()
        mainThread.shutdownNow()
    }

    private val ready = VideoEngine.Snapshot(playWhenReady = true, ready = true, durationMs = 60_000, seekable = true, hasVideo = true)

    /** A version 3 sender written from the protocol. */
    private inner class Sender(port: Int) {
        val socket = Socket(loopback, port).apply { soTimeout = 3000 }
        private val input = DataInputStream(socket.getInputStream())

        init {
            open += this
            assertEquals(VERSION, next().first)
            send(VERSION, """{"version":3}""")
            await(INITIAL)
            await(PLAYBACK_UPDATE)
        }

        fun send(opcode: Int, body: String? = null) {
            val bytes = body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
            val packet = ByteBuffer.allocate(5 + bytes.size).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size + 1).put(opcode.toByte()).put(bytes).array()
            socket.getOutputStream().run { write(packet); flush() }
        }

        fun next(): Pair<Int, JSONObject?> {
            val header = ByteArray(5)
            input.readFully(header)
            val size = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val body = ByteArray(size - 1).also { input.readFully(it) }
            return (header[4].toInt() and 0xff) to (if (body.isEmpty()) null else JSONObject(String(body, Charsets.UTF_8)))
        }

        /** The first packet of [opcode] whose body passes [where], skipping the rest. */
        fun await(opcode: Int, where: (JSONObject) -> Boolean = { true }): JSONObject {
            while (true) {
                val (op, body) = next()
                if (op == opcode && where(body ?: JSONObject())) return body ?: JSONObject()
            }
        }

        fun close() = try { socket.close() } catch (_: IOException) {}
    }

    private fun until(what: String, check: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000 // CI runners are slow; a pass returns at once
        while (!check()) {
            if (System.currentTimeMillis() > end) fail("timed out waiting for $what")
            Thread.sleep(10)
        }
    }

    @Test fun aCastPlaysAndTheSenderFollowsAndControlsIt() {
        source.start()
        val phone = Sender(source.boundPort)
        phone.send(PLAY, """{"container":"video/mp4","url":"https://cdn.example.com/clip.mp4","time":5,"volume":0.5,""" +
            """"headers":{"Referer":"https://example.com/"},"metadata":{"type":0,"title":"Clip"}}""")
        until("the load") { "load https://cdn.example.com/clip.mp4 5000" in engine.calls }
        val item = onMain { hub.state.item!! }
        assertEquals(VideoSource.FCAST, item.source)
        assertEquals("Clip", item.title)
        assertEquals(mapOf("Referer" to "https://example.com/"), engine.headers)
        assertEquals(0.5, phone.await(VOLUME_UPDATE).getDouble("volume"), 1e-9)

        onMain { engine.report(ready) }
        val playing = phone.await(PLAYBACK_UPDATE) { it.getInt("state") == PlaybackState.PLAYING.ordinal }
        assertEquals(60.0, playing.getDouble("duration"), 1e-9)

        phone.send(PAUSE)
        until("the pause") { "pause" in engine.calls }
        phone.send(SEEK, """{"time":30}""")
        until("the seek") { "seek 30000" in engine.calls }
        phone.send(SET_SPEED, """{"speed":1.5}""")
        until("the speed") { "speed 1.5" in engine.calls }

        // The stream's level, never the panel's: the engine's gain follows the sender, and the sender hears it.
        phone.send(SET_VOLUME, """{"volume":0.25}""")
        assertEquals(0.25, phone.await(VOLUME_UPDATE) { it.getDouble("volume") == 0.25 }.getDouble("volume"), 1e-9)
        assertEquals(0.25f, engine.stream, 1e-6f)

        // Close on the panel: the sender hears it stopped, and nothing plays.
        onMain { c.close() }
        phone.await(PLAYBACK_UPDATE) { it.getInt("state") == PlaybackState.IDLE.ordinal }
        phone.await(PLAY_UPDATE) { !it.has("playData") }
    }

    @Test fun theSendersStopClosesThePlayer() {
        source.start()
        val phone = Sender(source.boundPort)
        phone.send(PLAY, """{"container":"audio/mpeg","url":"https://cdn.example.com/episode"}""")
        until("the load") { engine.calls.toList().any { it.startsWith("load") } }
        assertFalse("an audio type plays as the Now playing card", onMain { hub.state.hasVideo })
        phone.send(STOP)
        until("the stop") { onMain { hub.state.phase } == Phase.IDLE }
    }

    @Test fun homeAssistantReplacesACastAndTheSenderHearsItStopped() {
        source.start()
        val phone = Sender(source.boundPort)
        phone.send(PLAY, """{"container":"video/mp4","url":"https://cdn.example.com/clip.mp4"}""")
        until("the load") { engine.calls.toList().any { it.startsWith("load") } }
        c.play(VideoItem("https://cdn.example.com/doorbell.mp4", "Doorbell"))
        phone.await(PLAYBACK_UPDATE) { it.getInt("state") == PlaybackState.IDLE.ordinal }
        phone.await(PLAY_UPDATE) { !it.has("playData") }
        // The phone's pause can't touch Home Assistant's item.
        engine.calls.clear()
        phone.send(PAUSE)
        Thread.sleep(200)
        onMain { }
        assertFalse("pause" in engine.calls)
    }

    @Test fun picturesPlaylistsAndManifestsAreRefusedInWords() {
        source.start()
        val phone = Sender(source.boundPort)
        phone.send(PLAY, """{"container":"image/jpeg","url":"https://cdn.example.com/photo.jpg"}""")
        assertEquals(FcastSource.NO_PICTURES, phone.await(PLAYBACK_ERROR).getString("message"))
        phone.send(PLAY, """{"container":"application/dash+xml","content":"<MPD/>"}""")
        assertEquals(FcastSource.NEEDS_LINK, phone.await(PLAYBACK_ERROR).getString("message"))
        phone.send(PLAY, """{"container":"video/mp4","url":"file:///sdcard/clip.mp4"}""")
        phone.await(PLAYBACK_ERROR)
        assertTrue(engine.calls.toList().none { it.startsWith("load") })
    }

    @Test fun anItemFromARequest() {
        val hls = FcastSource.item(PlayRequest("application/vnd.apple.mpegurl", url = "https://cdn.example.com/live", time = 12.5))
        assertEquals(12_500, hls.startMs)
        assertEquals(VideoSource.FCAST, hls.source)
        assertEquals("application/x-mpegURL", ExoVideoEngine.mediaMime(hls.mimeType))
        assertTrue(FcastSource.item(PlayRequest("audio/mp4", url = "https://cdn.example.com/a")).looksLikeAudio)
        assertNull(ExoVideoEngine.mediaMime("video/mp4"))
        val p = FcastSource.playback(VideoState(phase = Phase.PAUSED, durationMs = 90_000, speed = 1.5f), 4_500)
        assertEquals(PlaybackState.PAUSED, p.state)
        assertEquals(4.5, p.time, 1e-9)
        assertEquals(90.0, p.duration, 1e-9)
        assertEquals(1.5, p.speed, 1e-9)
        assertEquals(0.0, FcastSource.playback(VideoState(live = true), 0).duration, 1e-9)
    }

    @Test fun theSwitchStartsAndStopsTheReceiver() {
        val ctx = PaneContext(
            app, { app.getSharedPreferences("video-pane-test-$it", 0) },
            DeviceIdentity("test", "Test", "02:00:00:00:00:01", "x", "x", "x", "x", 0),
            publishStates = {}, emit = {}, entitiesChanged = {}, sendEvent = { _, _ -> },
            build = AppBuild("1.0.0", 10000, debug = false),
        )
        val pane = VideoPane(
            ctx, VideoHub(), FakeEngine(),
            screen = object : VideoScreen { override fun wake() {}; override fun keepOn(on: Boolean) {} },
            haBase = { null }, main = main, schedule = { _, _ -> {} },
            newFcast = { cast, changed -> FcastSource(app, { "Test" }, "1.0", cast, changed, announce = false, port = 0, bind = loopback) },
        )
        val switch = pane.entities().filterIsInstance<SwitchEntity>().single { it.objectId == VideoPane.FCAST_SWITCH }
        assertTrue("disabled in Home Assistant until enabled", switch.disabledByDefault)
        assertTrue("an encrypted connection only", switch.authOnly)
        assertFalse("off by default", pane.fcastOn)

        pane.start()
        try {
            Thread.sleep(100)
            assertFalse("off: not listening", pane.fcast.started)
            pane.setFcast(true)
            until("the receiver") { pane.fcast.status.running }
            Socket(loopback, pane.fcast.boundPort).close()
            // The receiver counts the connection and then hears it close, in its own time: the line may read
            // "1 sender connected" for a moment, before or after this test looks. Wait for the idle line itself.
            until("the idle line") { VideoDefinition.fcastText(pane.fcast.status) == "Ready. Pick this panel in Grayjay or an FCast app" }
            pane.setFcast(false)
            until("the stop") { !pane.fcast.started }
            assertFalse(pane.fcast.status.running)
        } finally {
            pane.setFcast(false)
            pane.stop()
        }
        assertFalse(pane.fcast.started)
    }

    @Test fun missingNsdServiceStartsUnannouncedWithoutCrashing() {
        val base = org.robolectric.RuntimeEnvironment.getApplication()
        val ctx = object : android.content.ContextWrapper(base) {
            override fun getSystemService(name: String): Any? =
                if (name == android.content.Context.NSD_SERVICE) null else super.getSystemService(name)
        }
        val unannounced = FcastSource(ctx, { "Glassworks" }, "1.0", { c.cast }, {}, announce = true, port = 0, bind = loopback)
        unannounced.start()
        try {
            assertTrue(unannounced.status.running)
            assertFalse(unannounced.status.announced)
        } finally {
            unannounced.stop()
        }
    }

    private companion object {
        const val PLAY = 1
        const val PAUSE = 2
        const val STOP = 4
        const val SEEK = 5
        const val PLAYBACK_UPDATE = 6
        const val VOLUME_UPDATE = 7
        const val SET_VOLUME = 8
        const val PLAYBACK_ERROR = 9
        const val SET_SPEED = 10
        const val VERSION = 11
        const val INITIAL = 14
        const val PLAY_UPDATE = 15
    }
}
