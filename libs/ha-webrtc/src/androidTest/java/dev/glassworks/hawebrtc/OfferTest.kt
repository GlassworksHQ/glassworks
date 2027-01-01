package dev.glassworks.hawebrtc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import livekit.org.webrtc.DefaultVideoDecoderFactory
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.SoftwareVideoEncoderFactory
import livekit.org.webrtc.VideoDecoderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** The offer libwebrtc really makes, on the device it runs on; CI runs it on an API 23 emulator. */
@RunWith(AndroidJUnit4::class)
class OfferTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private object Unheard : WebRtcPeer.Events, MicrophoneEvents {
        override fun onLocalCandidate(candidate: IceCandidateInit) {}
        override fun onConnectionState(state: PeerState) {}
        override fun onFrame(width: Int, height: Int) {}
        override fun onRecordingError() {}
        override fun onLevel(level: Float) {}
    }

    @Test fun rapidReopenAndConcurrentTalkKeepSeparateNativeFactories() {
        val context = instrumentation.targetContext
        val camera = WebRtcRuntime.passive
        val standard = WebRtcRuntime.standard
        val first = camera.acquire(context)
        camera.release()
        val second = camera.acquire(context)
        try {
            val talk = standard.acquire(context)
            try {
                assertTrue(first.factory === second.factory)
                assertTrue(second.factory !== talk.factory)
                assertTrue(camera.playout !== standard.playout)
                assertTrue(second.playout === camera.playout)
                assertTrue(talk.playout === standard.playout)
            } finally {
                standard.release()
            }
        } finally {
            camera.release()
        }
    }

    private fun sdp(factory: PeerConnectionFactory, audio: Boolean, dataChannel: String?, talk: Boolean = false): String {
        lateinit var view: VideoTextureView
        instrumentation.runOnMainSync { view = VideoTextureView(instrumentation.targetContext, VideoScaling.FIT) }
        val scheduler = HaWebRtcPlayer.HandlerScheduler(android.os.Handler(android.os.Looper.getMainLooper()))
        val peer = LibWebRtcPeer(factory, WebRtcClientConfig(dataChannel = dataChannel), audio, view, Unheard, scheduler, WebRtcRuntime.standard.playout, sendAudio = talk)
        try {
            val answers = ArrayBlockingQueue<Result<String>>(1)
            peer.createOffer({ answers.offer(Result.success(it)) }, { answers.offer(Result.failure(IllegalStateException(it))) })
            return checkNotNull(answers.poll(20, TimeUnit.SECONDS)) { "no offer in 20 s" }.getOrThrow()
        } finally {
            peer.close()
        }
    }

    /** Each media section of a player's offer: its kind and its direction. */
    private fun offer(audio: Boolean, dataChannel: String?): List<Pair<String, String?>> {
        val runtime = WebRtcRuntime.standard.acquire(instrumentation.targetContext)
        try {
            return sdp(runtime.factory, audio, dataChannel).split(Regex("(?m)^(?=m=)")).drop(1).map { section ->
                section.substring(2).substringBefore(' ') to Regex("(?m)^a=(sendrecv|sendonly|recvonly|inactive)\\s*$").find(section)?.groupValues?.get(1)
            }
        } finally {
            WebRtcRuntime.standard.release()
        }
    }

    // Keep every media section, payload number, format parameter and attribute in order. Never print
    // either SDP to the test log, even on failure.
    private fun normalized(sdp: String): List<String> {
        val ids = mutableMapOf<String, Int>()
        fun id(value: String) = ids.getOrPut(value) { ids.size }
        return sdp.lines().map { line ->
            line.replace(Regex("^(o=- |m=\\w+ )\\d+")) { it.groupValues[1] + "*" }
                .replace(Regex("^(a=ice-(?:ufrag|pwd):|a=fingerprint:[^ ]+ )\\S+")) { it.groupValues[1] + "*" }
                .replace(Regex("^a=ssrc:(\\d+)")) { "a=ssrc:" + id(it.groupValues[1]) }
                .replace(Regex(" cname:(\\S+)")) { " cname:" + id(it.groupValues[1]) }
                .replace(Regex("(msid:\\S+ )(\\S+)")) { it.groupValues[1] + id(it.groupValues[2]) }
        }
    }

    @Test fun cachedAndUncachedFactoriesOfferTheSameMediaIncludingTwoWayTalk() {
        val runtime = WebRtcRuntime.standard.acquire(instrumentation.targetContext)
        try {
            val uncached = PeerConnectionFactory.builder()
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(runtime.egl))
                .setVideoEncoderFactory(SoftwareVideoEncoderFactory())
                .createPeerConnectionFactory()
            try {
                fun compare(audio: Boolean, data: String? = null, talk: Boolean = false) {
                    val expected = normalized(sdp(uncached, audio, data, talk))
                    val actual = normalized(sdp(runtime.factory, audio, data, talk))
                    assertTrue("offer differs (audio=$audio, data=$data, talk=$talk)", expected == actual)
                    if (talk) assertTrue("missing two-way audio", "a=sendrecv" in actual)
                }
                compare(audio = false)
                compare(audio = true)
                compare(audio = false, data = "dataSendChannel")
                compare(audio = true, talk = true)
            } finally {
                uncached.dispose()
            }
        } finally {
            WebRtcRuntime.standard.release()
        }
    }

    @Test fun platformCodecsAndFallbackDecodersStayInOrder() {
        val runtime = WebRtcRuntime.standard.acquire(instrumentation.targetContext)
        try {
            val original = DefaultVideoDecoderFactory(runtime.egl)
            val cached = CachedVideoDecoderFactory(original)
            val expected = original.supportedCodecs
            assertTrue(expected.isNotEmpty())
            repeat(2) {
                val actual = cached.supportedCodecs
                assertEquals(expected.map { it.name }, actual.map { it.name })
                assertEquals(expected.map { it.params }, actual.map { it.params })
                assertEquals(expected.map { it.scalabilityModes }, actual.map { it.scalabilityModes })
            }
            // Only choose a decoder. No codec is initialized and no video is sent.
            fun chosen(factory: VideoDecoderFactory) = expected.map { factory.createDecoder(it)?.javaClass }
            assertEquals(chosen(original), chosen(cached))
        } finally {
            WebRtcRuntime.standard.release()
        }
    }

    /** What Google's Nest cameras require, muted or not (#3910). */
    @Test fun audioThenVideoThenTheDataChannelWhetherOrNotTheSoundIsPlayed() {
        for (audio in listOf(false, true)) {
            val sections = offer(audio, "dataSendChannel")
            assertEquals("audio $audio", listOf("audio", "video", "application"), sections.map { it.first })
            assertEquals("only to receive", listOf("recvonly", "recvonly"), sections.take(2).map { it.second })
        }
    }

    /** Sound nobody hears costs a panel work, so a camera that doesn't need it isn't asked (#3970). */
    @Test fun withoutADataChannelVideoAlone() {
        assertEquals(listOf("video" to "recvonly"), offer(audio = false, dataChannel = null))
    }

    @Test fun soundThatIsPlayedIsAlwaysAskedFor() {
        assertEquals(listOf("audio" to "recvonly", "video" to "recvonly"), offer(audio = true, dataChannel = null))
    }
}
