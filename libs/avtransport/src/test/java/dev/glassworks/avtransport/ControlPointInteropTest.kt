package dev.glassworks.avtransport

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * async_upnp_client (Apache-2.0), the library Home Assistant's DLNA integration uses, drives the renderer from
 * `interop/control_point.py`: discovery by M-SEARCH, the descriptions in strict mode, subscriptions with its own event
 * server, then play, seek, volume, mute, pause and stop the way Home Assistant does, checking the state each event
 * brings. The listener below plays the player's part. It's the renderer's check against a control point we didn't
 * write, the way `raop` runs against pyatv. Skipped unless `AVTRANSPORT_PYTHON` points at a Python that has it:
 *
 *     python3.12 -m venv /tmp/avtransport-venv
 *     /tmp/avtransport-venv/bin/pip install --require-hashes --only-binary :all: -r libs/avtransport/test-requirements.txt
 *     AVTRANSPORT_PYTHON=/tmp/avtransport-venv/bin/python \
 *       ./gradlew :avtransport:testDebugUnitTest --tests '*ControlPointInteropTest*'
 */
class ControlPointInteropTest {
    private val python = System.getenv("AVTRANSPORT_PYTHON")
    private val calls = CopyOnWriteArrayList<String>()
    private lateinit var renderer: AvTransportRenderer
    private val listener = object : AvTransportRenderer.Listener {
        override fun onSetUri(uri: String, metadata: MediaMetadata?) {
            calls += "uri $uri ${metadata?.title} ${metadata?.artist} ${metadata?.mimeType}"
            renderer.transportChanged(TransportState.STOPPED, 0, 180_000)
        }
        override fun onPlay() {
            calls += "play"
            renderer.transportChanged(TransportState.PLAYING, positionMs = if ("seek 42000" in calls) 42_000 else 0, durationMs = 180_000)
        }
        override fun onPause() { calls += "pause"; renderer.transportChanged(TransportState.PAUSED, 42_000, 180_000) }
        override fun onStop() { calls += "stop"; renderer.transportChanged(TransportState.STOPPED, 0, 180_000) }
        override fun onSeek(positionMs: Long) { calls += "seek $positionMs"; renderer.transportChanged(TransportState.PLAYING, positionMs, 180_000) }
        override fun onVolume(volume: Int) { calls += "volume $volume"; renderer.volumeChanged(volume, renderer.muted) }
        override fun onMute(muted: Boolean) { calls += "mute $muted"; renderer.volumeChanged(renderer.volume, muted) }
    }

    private var child: Process? = null

    @After fun stop() {
        child?.destroyForcibly()
        if (::renderer.isInitialized) renderer.stop()
    }

    @Test fun homeAssistantsControlPointPlaysPausesSeeksAndSetsTheVolume() {
        assumeTrue("AVTRANSPORT_PYTHON not set", python != null)
        renderer = AvTransportRenderer("Interop renderer", AvTransportRenderer.deviceUuid("interop"), listener).apply {
            joinGroup = false // loopback: the control point searches by unicast
            notifyTarget = InetSocketAddress(Loopback.HOST, 9) // announcements go nowhere
        }
        renderer.start(Loopback.HOST, httpPort = 0, ssdpPort = 0)
        val p = ProcessBuilder(python, "-I", File("interop/control_point.py").absolutePath, renderer.ssdpPort.toString())
            .redirectErrorStream(true).start()
        child = p
        // Read its output on a thread of its own, so the timeout below runs even if the child hangs with it open.
        val output = StringBuffer()
        val reader = Thread {
            try { p.inputStream.bufferedReader().forEachLine { output.append(it).append('\n') } } catch (_: java.io.IOException) {}
        }.apply { isDaemon = true; start() }
        val finished = p.waitFor(60, TimeUnit.SECONDS)
        if (!finished) p.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
        reader.join(5_000)
        val log = output.toString()
        assertTrue("the control point timed out:\n$log", finished)
        assertEquals("the control point failed:\n$log", 0, p.exitValue())
        assertTrue(log, log.trimEnd().endsWith("PASS"))
        println(log)

        assertEquals(
            listOf(
                "uri http://192.0.2.10/media/song.mp3?id=1&format=mp3 Rock & Roll <Live> The Example Band audio/mpeg",
                "play", "seek 42000", "volume 30", "mute true", "mute false", "pause", "play", "stop",
            ),
            calls,
        )
        Thread.sleep(300)
        assertEquals("it unsubscribed", 0, renderer.subscriptionCount)
    }
}
