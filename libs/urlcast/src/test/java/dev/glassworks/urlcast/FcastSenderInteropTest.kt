package dev.glassworks.urlcast

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * A sender built on FUTO's FCast sender SDK (MIT), the library FCast's own apps cast with, drives the receiver:
 * load, pause, resume, seek, volume, speed, stop, and it waits to hear the receiver's playback and volume back.
 * It's the receiver's check against a sender we didn't write, the way `raop` runs against pyatv. Skipped unless
 * `URLCAST_SENDER` points at the sender in `interop/`:
 *
 *     cargo build --release --locked --manifest-path libs/urlcast/interop/Cargo.toml
 *     URLCAST_SENDER=libs/urlcast/interop/target/release/urlcast-interop-sender \
 *       ./gradlew :urlcast:testDebugUnitTest --tests '*FcastSenderInteropTest*'
 */
class FcastSenderInteropTest {
    @get:Rule val files = TemporaryFolder()
    private val sender = System.getenv("URLCAST_SENDER")
    private val calls = CopyOnWriteArrayList<String>()
    private val senders = CopyOnWriteArrayList<Sender>()
    private lateinit var receiver: UrlcastReceiver
    private val listener = object : UrlcastReceiver.Listener {
        override fun onPlay(request: PlayRequest) {
            calls += "play ${request.container} ${request.url} t=${request.time} v=${request.volume} " +
                "${request.headers} ${request.metadata?.title}"
            receiver.playbackChanged(Playback(PlaybackState.PLAYING, time = 12.5, duration = 60.0))
        }
        override fun onPause() { calls += "pause"; receiver.playbackChanged(Playback(PlaybackState.PAUSED, 12.5, 60.0)) }
        override fun onResume() { calls += "resume"; receiver.playbackChanged(Playback(PlaybackState.PLAYING, 12.5, 60.0)) }
        override fun onSeek(seconds: Double) { calls += "seek $seconds" }
        override fun onSetVolume(volume: Double) { calls += "volume $volume"; receiver.volumeChanged(volume) }
        override fun onSetSpeed(speed: Double) { calls += "speed $speed" }
        override fun onStop() { calls += "stop"; receiver.playbackChanged(Playback.IDLE) }
        override fun onSendersChanged(senders: List<Sender>) { this@FcastSenderInteropTest.senders += senders }
    }

    @After fun stop() { if (::receiver.isInitialized) receiver.stop() }

    @Test fun theSdkCastsAndControlsPlayback() {
        assumeTrue("URLCAST_SENDER not set", sender != null)
        receiver = UrlcastReceiver("Interop", listener)
        val port = receiver.start(0, InetAddress.getLoopbackAddress())
        val output = files.newFile()
        val p = ProcessBuilder(sender, port.toString(), "http://192.0.2.10/clip.mp4")
            .redirectErrorStream(true).redirectOutput(output).start()
        val finished = try {
            p.waitFor(60, TimeUnit.SECONDS)
        } finally {
            if (p.isAlive) {
                p.destroyForcibly()
                p.waitFor(5, TimeUnit.SECONDS)
            }
        }
        val log = output.readText()
        assertTrue("the sender timed out:\n$log", finished)
        assertEquals("the sender failed:\n$log", 0, p.exitValue())
        assertTrue(log, log.contains("step done"))

        assertEquals(
            listOf(
                "play video/mp4 http://192.0.2.10/clip.mp4 t=5.0 v=0.5 {Referer=https://example.com/} Interop",
                "pause", "resume", "seek 30.0", "volume 0.25", "speed 1.5", "stop",
            ),
            calls.toList(),
        )
        val introduced = senders.firstOrNull { it.appName != null }
        assertEquals("the SDK speaks version 3 to us", 3, introduced?.version)
        assertEquals("Interop sender", introduced?.displayName)
        assertEquals("urlcast interop", introduced?.appName)
    }
}
