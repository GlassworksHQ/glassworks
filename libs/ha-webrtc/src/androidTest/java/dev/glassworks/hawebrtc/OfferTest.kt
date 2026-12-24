package dev.glassworks.hawebrtc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** The offer libwebrtc really makes, on the device it runs on; CI runs it on an API 23 emulator. */
@RunWith(AndroidJUnit4::class)
class OfferTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private object Unheard : WebRtcPeer.Events {
        override fun onLocalCandidate(candidate: IceCandidateInit) {}
        override fun onConnectionState(state: PeerState) {}
        override fun onFrame(width: Int, height: Int) {}
    }

    /** Each media section of a player's offer: its kind and its direction. */
    private fun offer(audio: Boolean, dataChannel: String?): List<Pair<String, String?>> {
        lateinit var view: VideoTextureView
        instrumentation.runOnMainSync { view = VideoTextureView(instrumentation.targetContext, VideoScaling.FIT) }
        val runtime = WebRtcRuntime.acquire(instrumentation.targetContext)
        try {
            val peer = LibWebRtcPeer(runtime.factory, WebRtcClientConfig(dataChannel = dataChannel), audio, view, Unheard)
            try {
                val answers = ArrayBlockingQueue<Result<String>>(1)
                peer.createOffer({ answers.offer(Result.success(it)) }, { answers.offer(Result.failure(IllegalStateException(it))) })
                val sdp = checkNotNull(answers.poll(20, TimeUnit.SECONDS)) { "no offer in 20 s" }.getOrThrow()
                return sdp.split(Regex("(?m)^(?=m=)")).drop(1).map { section ->
                    section.substring(2).substringBefore(' ') to Regex("(?m)^a=(sendrecv|sendonly|recvonly|inactive)\\s*$").find(section)?.groupValues?.get(1)
                }
            } finally {
                peer.close()
            }
        } finally {
            WebRtcRuntime.release()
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
