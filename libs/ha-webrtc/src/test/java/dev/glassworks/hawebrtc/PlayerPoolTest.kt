package dev.glassworks.hawebrtc

import android.Manifest
import android.content.Context
import android.os.Looper
import android.view.View
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.VideoFrame
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** Which pool a player takes its libwebrtc parts from, and that it gives each one back there once. */
@RunWith(RobolectricTestRunner::class)
class PlayerPoolTest {
    private val context = RuntimeEnvironment.getApplication()

    /** Every pool's calls, in order, with the pool's name. */
    private val log = java.util.Collections.synchronizedList(ArrayList<String>())
    private val channel = FakeChannel()

    private inner class Peer(private val pool: Pool, private val talk: Boolean, config: WebRtcClientConfig, audio: Boolean, events: WebRtcPeer.Events) :
        FakePeer(config, audio, events), PlayerPeer {
        init { pool.playout.join(talk) { log += "${pool.name} sound $it" } }
        override fun setMuted(muted: Boolean) {}
        override fun replaceMicrophone(enabled: Boolean) = true
        override fun close() {
            if (!closed) pool.playout.leave(talk) { log += "${pool.name} sound $it" }
            super.close()
        }
    }

    private inner class Pool(val name: String) : PlayerPool, PlayerParts {
        val playout = Playout()
        val waiting = ArrayList<(Result<PlayerParts>) -> Unit>()
        override val egl = EglBase.Context { 0L }

        override fun prepare(context: Context, done: (Result<PlayerParts>) -> Unit): StreamScheduler.Cancellable {
            log += "$name prepare"
            waiting += done
            return StreamScheduler.Cancellable { log += "$name cancel" }
        }

        override fun release() { log += "$name release" }

        override fun peer(seat: PeerSeat, config: WebRtcClientConfig, audio: Boolean, events: WebRtcPeer.Events, sendAudio: Boolean): PlayerPeer {
            log += "$name peer" + if (sendAudio) " talk" else ""
            return Peer(this, sendAudio, config, audio, events)
        }

        fun ready() = waiting.removeAt(0)(Result.success(this))
    }

    private class Video(context: Context, private val broken: Boolean) : VideoOutput {
        override val view = View(context)
        override var scaling = VideoScaling.FIT
        override var onDrawn: FrameDrawn? = null
        override var rendering = true
        override val surfaceReady = true
        override var onSurface: ((Boolean) -> Unit)? = null
        override fun init(egl: EglBase.Context) { if (broken) throw IllegalStateException("no EGL config") }
        override fun release() {}
        override fun onFrame(frame: VideoFrame) {}
    }

    private fun options(passive: Boolean = false, audio: Boolean = false) =
        HaWebRtcPlayer.Options(HaWebRtcStream.Options(audio = audio), VideoScaling.FIT, VideoViewKind.TEXTURE_VIEW, passive)

    private fun player(pool: Pool, options: HaWebRtcPlayer.Options, broken: Boolean = false) =
        HaWebRtcPlayer(context, channel, "camera.garden", options, pool, Video(context, broken))

    private fun eventually(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (!done()) {
            assertTrue("$what: $log", System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    private fun logged(entry: String) = eventually(entry) { entry in log }

    /** Plays [player] up to its first peer. */
    private fun play(player: HaWebRtcPlayer, pool: Pool) {
        val asked = channel.calls.size
        player.start()
        eventually("the client configuration is asked for") { channel.calls.size > asked }
        pool.ready()
        channel.answerConfig()
        logged("${pool.name} peer")
    }

    private fun gone(player: HaWebRtcPlayer) {
        val closed = java.util.concurrent.CountDownLatch(1)
        player.close { closed.countDown() }
        eventually("closed") { closed.count == 0L }
    }

    @Before fun noFailureYet() { WebRtcRuntime.rendererUnavailable = null }
    @After fun forgetTheFailure() { WebRtcRuntime.rendererUnavailable = null }

    @Test fun eachPlayerTakesThePoolItsOptionsName() {
        fun pool(options: HaWebRtcPlayer.Options) = HaWebRtcPlayer(context, channel, "camera.garden", options).let { it.close(); it.pool }
        assertSame(WebRtcRuntime.passive, pool(options(passive = true)))
        assertSame(WebRtcRuntime.standard, pool(options()))
        assertSame(WebRtcRuntime.standard, pool(options(audio = true)))
        assertSame(WebRtcRuntime.standard, HaWebRtcPlayer(context, channel, "camera.garden").let { it.close(); it.pool })
    }

    @Test fun aPassiveAStandardAndATalkPlayerEachStayInTheirOwnPool() {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        try {
            val passive = Pool("passive")
            val standard = Pool("standard")
            val card = player(passive, options(passive = true))
            play(card, passive)
            val plain = player(standard, options())
            play(plain, standard)
            gone(plain)
            log.clear()
            val talk = player(standard, options(audio = true))
            play(talk, standard)
            val asked = channel.calls.size
            talk.setMicrophoneEnabled(true)
            eventually("the talking peer's configuration") { channel.calls.size > asked }
            channel.answerConfig()
            logged("standard sound true")
            gone(talk)
            assertEquals(listOf("standard prepare", "standard peer", "standard sound false", "standard peer talk", "standard sound true",
                "standard cancel", "standard sound false", "standard release"), log.toList())
            log.clear()
            gone(card)
            assertEquals(listOf("passive cancel", "passive release"), log.toList())
        } finally {
            shadowOf(context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        }
    }

    @Test fun partsThatArriveAfterTheCloseGoBackToTheirPool() {
        for (passive in listOf(true, false)) {
            log.clear()
            val pool = Pool("own")
            val player = player(pool, options(passive = passive))
            val asked = channel.calls.size
            player.start()
            eventually("started") { channel.calls.size > asked }
            gone(player)
            assertEquals(listOf("own prepare", "own cancel"), log.toList())
            pool.ready()
            logged("own release")
            assertEquals(listOf("own prepare", "own cancel", "own release"), log.toList())
        }
    }

    @Test fun aRendererThatFailsGivesItsPartsBackOnce() {
        for (passive in listOf(true, false)) {
            log.clear()
            WebRtcRuntime.rendererUnavailable = null
            val pool = Pool("own")
            val player = player(pool, options(passive = passive), broken = true)
            var error: HaError? = null
            player.listener = object : HaWebRtcPlayer.Listener {
                override fun onFirstFrame(sinceStartMs: Long, width: Int, height: Int) = throw AssertionError()
                override fun onError(e: HaError) { error = e }
            }
            player.start()
            pool.ready()
            eventually("the error") { error != null }
            assertEquals(HaWebRtcStream.START_FAILED, error?.code)
            gone(player)
            assertEquals(listOf("own prepare", "own release", "own cancel"), log.toList())
        }
    }
}
