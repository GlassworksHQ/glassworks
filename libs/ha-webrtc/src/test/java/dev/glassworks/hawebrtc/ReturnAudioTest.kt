package dev.glassworks.hawebrtc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** ha-web-rtc-player.ts (20261125.1), toggleMicrophone and _failStart. */
class ReturnAudioTest {
    private class TalkPeer(config: WebRtcClientConfig, events: WebRtcPeer.Events) :
        FakePeer(config, true, events), MicrophonePeer {
        var recording = false
        private val input = PeerRecording { recording = it }
        init { input.attached() }
        var rejectSwap = false
        override fun replaceMicrophone(enabled: Boolean): Boolean {
            if (rejectSwap) return false
            if (enabled) input.attached() else recording = false
            return true
        }

        override fun close() {
            input.dispose(recording) {
                check(!recording) { "recording during disposal" }
                super.close()
            }
        }
    }

    private val channel = FakeChannel()
    private val clock = ManualScheduler()
    private val receive = FakePeers()
    private val talks = mutableListOf<TalkPeer>()
    private val states = mutableListOf<MicrophoneState>()
    private val stream = HaWebRtcStream(channel, "camera.door", receive, clock, HaWebRtcStream.Options(audio = true)).apply {
        microphonePeers = WebRtcPeer.Factory { config, _, events -> TalkPeer(config, events).also(talks::add) }
        onMicrophone = { states += it }
    }

    private fun play() {
        stream.start()
        channel.answerConfig()
        clock.runAll()
        val peer = receive.last
        assertTrue(peer.audio)
        assertTrue(talks.isEmpty())
        answer(peer)
    }

    private fun answer(peer: FakePeer) {
        peer.offer()
        clock.runAll()
        channel.subs.last().answer("v=0 answer")
        clock.runAll()
        peer.answerSet()
        peer.events.onConnectionState(PeerState.CONNECTED)
        peer.events.onFrame(640, 480)
        clock.runAll()
    }

    private fun talk(): TalkPeer {
        stream.setMicrophoneEnabled(true)
        assertEquals(listOf(MicrophoneState.CONNECTING), states)
        channel.answerConfig()
        clock.runAll()
        return talks.single()
    }

    @Test fun talkDuringFactorySetupUsesOnlyTheNewSendRecvSession() {
        stream.preparing = true
        stream.start()
        channel.answerConfig()
        clock.runAll()
        stream.setMicrophoneEnabled(true)
        channel.answerConfig()
        clock.runAll()
        assertTrue(talks.isEmpty())
        stream.preparing = false
        val peer = talks.single()
        assertTrue(receive.made.isEmpty())
        answer(peer)
        assertEquals(MicrophoneState.ON, states.last())
        stream.setMicrophoneEnabled(false)
        assertFalse(peer.recording)
        assertFalse(peer.closed)
    }

    @Test fun talkWhileWaitingForTheFirstFrameSupersedesThePlaybackOffer() {
        stream.start()
        channel.answerConfig()
        clock.runAll()
        val old = receive.last
        val peer = talk()
        assertTrue(old.closed)
        old.offer()
        clock.runAll()
        assertTrue(channel.subs.isEmpty())
        answer(peer)
        assertEquals(MicrophoneState.ON, states.last())
    }

    @Test fun anotherEnableDuringSetupOrRecordingLeavesTheSamePeerAlone() {
        play()
        val peer = talk()
        stream.setMicrophoneEnabled(true)
        assertFalse(peer.closed)
        assertEquals(listOf(MicrophoneState.CONNECTING), states)
        answer(peer)
        peer.rejectSwap = true
        stream.setMicrophoneEnabled(true)
        assertFalse(peer.closed)
        assertEquals(listOf(MicrophoneState.CONNECTING, MicrophoneState.ON), states)
        assertEquals(2, channel.callsOf(HaWebRtcSignaling.TYPE_CLIENT_CONFIG).size)
    }

    @Test fun retryKeepsTheActiveMicrophone() = checkReconnect { clock.advance(1000) }

    @Test fun channelRestoredDuringBackoffKeepsTheActiveMicrophone() = checkReconnect { stream.connectionRestored() }

    @Test fun aFailedOfferAfterChannelRestorationStillRetriesWithTheMicrophone() {
        play()
        val original = talk()
        answer(original)
        original.events.onConnectionState(PeerState.FAILED)
        clock.runAll()
        stream.connectionRestored()
        channel.answerConfig()
        clock.runAll()
        talks.last().offer()
        clock.runAll()
        channel.subs.last().error("offer_failed", "camera still reconnecting")
        clock.runAll()
        assertEquals(MicrophoneState.CONNECTING, states.last())
        clock.advance(1000)
        channel.answerConfig()
        clock.runAll()
        assertEquals(3, talks.size)
        answer(talks.last())
        assertEquals(MicrophoneState.ON, states.last())
        assertTrue(talks.last().recording)
    }

    @Test fun talkDuringPlaybackBackoffReplacesThePendingReconnect() {
        play()
        receive.last.events.onConnectionState(PeerState.FAILED)
        clock.runAll()
        val peer = talk()
        answer(peer)
        clock.advance(1000)
        assertEquals(2, channel.callsOf(HaWebRtcSignaling.TYPE_CLIENT_CONFIG).size)
        assertEquals(MicrophoneState.ON, states.last())
        assertTrue(peer.recording)
    }

    @Test fun theRecorderStartsOnAttachmentAndStopsBeforePeerDisposal() {
        play()
        val peer = talk()
        assertTrue(peer.recording)
        stream.close()
        assertFalse(peer.recording)
        assertTrue(peer.closed)
    }

    private fun checkReconnect(reconnect: () -> Unit) {
        play()
        val peer = talk()
        answer(peer)
        peer.events.onConnectionState(PeerState.FAILED)
        clock.runAll()
        assertFalse(peer.recording)
        assertEquals(MicrophoneState.CONNECTING, states.last())
        reconnect()
        channel.answerConfig()
        clock.runAll()
        assertEquals(2, talks.size)
        answer(talks.last())
        assertTrue(talks.last().recording)
        assertEquals(listOf(MicrophoneState.ON, MicrophoneState.CONNECTING, MicrophoneState.ON), states.takeLast(3))
    }

    @Test fun firstTalkStartsANewSessionThenOffAndOnReuseTheSender() {
        play()
        val peer = talk()
        assertTrue(receive.last.closed)
        assertTrue(channel.subs.single().cancelled)
        answer(peer)
        assertEquals(MicrophoneState.ON, states.last())
        stream.setMicrophoneEnabled(false)
        assertFalse(peer.recording)
        assertFalse(peer.closed)
        assertEquals(MicrophoneState.OFF, states.last())
        stream.setMicrophoneEnabled(true)
        assertTrue(peer.recording)
        assertEquals(MicrophoneState.ON, states.last())
        assertEquals(2, channel.callsOf(HaWebRtcSignaling.TYPE_CLIENT_CONFIG).size)
        stream.close()
        assertFalse(peer.recording)
    }

    @Test fun cancellingWhileGettingTheConfigCannotOpenTheMicrophoneLater() {
        play()
        stream.setMicrophoneEnabled(true)
        val request = channel.callsOf(HaWebRtcSignaling.TYPE_CLIENT_CONFIG).last()
        stream.setMicrophoneEnabled(false)
        request.onResult(FakeChannel.CONFIG)
        clock.runAll()
        assertTrue(talks.isEmpty())
        assertEquals(MicrophoneState.OFF, states.last())
        channel.answerConfig()
        clock.runAll()
        assertEquals(2, receive.made.size)
    }

    @Test fun rejectedTalkImmediatelyRestoresPlaybackWithoutAMicrophone() {
        play()
        val peer = talk()
        peer.offer()
        clock.runAll()
        channel.subs.last().error("offer_failed", "no return audio")
        clock.runAll()
        assertFalse(peer.recording)
        assertEquals(MicrophoneState.FAILED, states.last())
        channel.answerConfig()
        clock.runAll()
        assertEquals(2, receive.made.size)
        answer(receive.last)
        assertEquals(1, talks.size)
    }

    @Test fun hidingReleasesTheTrackBeforeIdleTeardownAndResumingCannotStartIt() {
        play()
        val peer = talk()
        answer(peer)
        stream.setActive(false)
        assertFalse(peer.recording)
        stream.setActive(true)
        clock.advance(100)
        assertFalse(peer.recording)
        assertEquals(MicrophoneState.OFF, states.last())
    }

    @Test fun aFailedDetachClosesThePeerToGuaranteeSilence() {
        play()
        val peer = talk()
        answer(peer)
        peer.rejectSwap = true
        stream.setMicrophoneEnabled(false)
        assertTrue(peer.closed)
        assertFalse(peer.recording)
        assertEquals(MicrophoneState.OFF, states.last())
    }

    @Test fun aRecordingFailureReleasesTheTrackAndLateSamplesAreIgnored() {
        play()
        val levels = mutableListOf<Float>()
        stream.onLevel = { levels += it }
        val peer = talk()
        answer(peer)
        val mic = peer.events as MicrophoneEvents
        mic.onLevel(0.7f)
        mic.onRecordingError()
        mic.onLevel(0.9f)
        clock.runAll()
        assertFalse(peer.recording)
        assertEquals(MicrophoneState.FAILED, states.last())
        assertEquals(listOf(0.7f), levels)
    }

    @Test fun meterUsesTheFrontendDecibelRangeAndReportsOnlyChangesInStepsOfFivePercent() {
        val levels = mutableListOf<Float>()
        val meter = MicrophoneMeter { levels += it }
        // Signed PCM16, 10 ms blocks. Silence, -40 dB, -20 dB, full scale and the first 50 ms of decay.
        fun sample(value: Int) {
            val bytes = ByteArray(960) { (if (it % 2 == 0) value else value shr 8).toByte() }
            meter.samples(bytes, 48000, 1)
        }
        sample(0)
        sample(0)
        sample(-328)
        sample(3277)
        sample(-32768)
        repeat(5) { sample(0) }
        assertEquals(listOf(0f, 0.4f, 0.8f, 1f, 0.95f, 0.9f, 0.85f), levels)
    }

    @Test fun cancellingDuringRetryStopsTheNextSessionFromSending() {
        play()
        val peer = talk()
        answer(peer)
        peer.events.onConnectionState(PeerState.FAILED)
        clock.runAll()
        assertFalse(peer.recording)
        assertEquals(MicrophoneState.CONNECTING, states.last())
        stream.setMicrophoneEnabled(false)
        clock.advance(1000)
        channel.answerConfig()
        clock.runAll()
        assertEquals(1, talks.size)
        assertEquals(2, receive.made.size)
        assertEquals(MicrophoneState.OFF, states.last())
    }

    @Test fun onlyOnePlayerCanOwnTheSharedRecorder() {
        val events = object : MicrophoneEvents {
            override fun onRecordingError() = Unit
            override fun onLevel(level: Float) = Unit
        }
        val first = WebRtcRuntime.Recorder(events)
        val second = WebRtcRuntime.Recorder(events)
        try {
            assertTrue(first.claim())
            assertFalse(second.claim())
            first.release()
            assertTrue(second.claim())
            first.release()
            assertFalse(first.claim())
        } finally {
            first.release()
            second.release()
        }
    }

    @Test fun aCameraWithAudioDisabledNeverCreatesASendingPeer() {
        val silent = HaWebRtcStream(channel, "camera.door", receive, clock)
        silent.microphonePeers = stream.microphonePeers
        silent.onMicrophone = { states += it }
        silent.start()
        channel.answerConfig()
        clock.runAll()
        answer(receive.last)
        silent.setMicrophoneEnabled(true)
        assertEquals(listOf(MicrophoneState.FAILED), states)
        assertTrue(talks.isEmpty())
        assertFalse(receive.last.closed)
    }
}
