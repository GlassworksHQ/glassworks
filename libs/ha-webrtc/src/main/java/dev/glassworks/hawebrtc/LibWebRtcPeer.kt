package dev.glassworks.hawebrtc

import livekit.org.webrtc.DataChannel
import livekit.org.webrtc.IceCandidate
import livekit.org.webrtc.MediaConstraints
import livekit.org.webrtc.MediaStream
import livekit.org.webrtc.MediaStreamTrack
import livekit.org.webrtc.PeerConnection
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.RtpReceiver
import livekit.org.webrtc.RtpSender
import livekit.org.webrtc.RtpTransceiver
import livekit.org.webrtc.SdpObserver
import livekit.org.webrtc.SessionDescription
import livekit.org.webrtc.VideoFrame
import livekit.org.webrtc.VideoSink
import livekit.org.webrtc.VideoTrack
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A [WebRtcPeer] on libwebrtc: one `PeerConnection` that offers audio where it's needed, then video, both recvonly, then
 * the data channel the camera names. [audio] says whether the sound may be played, and [muted] whether it's silent for
 * now ([Playout], [setMuted]). Its frames are drawn by [view].
 * A frame counts ([WebRtcPeer.Events.onFrame]) when [view] shows it, not when it is decoded: the renderer drops frames
 * while it has no surface to draw on.
 */
internal class LibWebRtcPeer(
    private val factory: PeerConnectionFactory,
    config: WebRtcClientConfig,
    audio: Boolean,
    private val view: VideoOutput,
    private val events: WebRtcPeer.Events,
    private val scheduler: StreamScheduler,
    /** The sound switch of the pool [factory] came from, never another pool's. */
    private val playout: Playout,
    sendAudio: Boolean = false,
    muted: Boolean = false,
    /** Whether the camera sends sound, once it has answered; only for a peer that may play it. On the player's thread. */
    private val onSound: (Boolean) -> Unit = {},
) : PlayerPeer {
    private val closed = AtomicBoolean(false)
    @Volatile private var receiving = true
    private val pc: PeerConnection
    private val recording: PeerRecording
    private val dataChannel: DataChannel?
    private val video: VideoTrack?
    private var audioChannel: RtpTransceiver? = null

    /** This player's sound may be heard: asked for, or the other side of a talk. */
    private val audible = audio || sendAudio

    // A receive transceiver can negotiate while the speaker is off. Wait for an answer
    // with sound and an explicit request to hear it before touching Android playout.
    private var silent = muted
    private var sendsSound = false
    private val speaker = Speaker(scheduler, ::play)
    private var heard = false
    private var soundChannel: RtpTransceiver? = null
    private var joined = false
    private var recorder: WebRtcRuntime.Recorder? = null

    private val frames = object : VideoSink {
        override fun onFrame(frame: VideoFrame) {
            if (closed.get() || !receiving) return
            view.onFrame(frame)
        }
    }

    private val drawn = FrameDrawn { w, h -> if (!closed.get() && receiving) events.onFrame(w, h) }

    init {
        val servers = config.iceServers.map { s ->
            PeerConnection.IceServer.builder(s.urls)
                .setUsername(s.username.orEmpty())
                .setPassword(s.credential.orEmpty())
                .createIceServer()
        }
        val rtc = PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            iceTransportsType = if (config.iceTransportPolicy == "relay") PeerConnection.IceTransportsType.RELAY
            else PeerConnection.IceTransportsType.ALL
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        pc = factory.createPeerConnection(rtc, Observer()) ?: throw IllegalStateException("libwebrtc could not create a peer connection")
        recording = PeerRecording(pc::setAudioRecording)
        // Owned here until the peer is made: on a failure part-way, both native references go before the throw.
        var channel: DataChannel? = null
        try {
            channel = config.dataChannel?.let { pc.createDataChannel(it, DataChannel.Init()) }
            playout.join(heard, pc::setAudioPlayout)
            joined = true
            val recvonly = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
            if (sendAudio) {
                val both = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_RECV)
                audioChannel = pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, both)
                soundChannel = audioChannel
                check(replaceMicrophone(true)) { "Cannot attach microphone" }
            } else if (audible || config.dataChannel != null) {
                // Sound that isn't played still costs its receiving and decoding (#3970), so only a camera that needs it in
                // the offer is asked for it muted. Google's Nest refuses an offer without audio, video and a data channel in
                // that order (#3910), and in Home Assistant only the Nest integration names a data channel. HA's own
                // frontend asks every camera.
                soundChannel = pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO, recvonly)
            }
            // Silent even while another player on the screen is heard.
            if (!heard) soundChannel?.receiver?.track()?.setEnabled(false)
            val transceiver = pc.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, recvonly)
            video = transceiver.receiver.track() as? VideoTrack
            video?.addSink(frames)
        } catch (e: Throwable) {
            closed.set(true)
            channel?.let { runCatching { it.dispose() } }
            disposeConnection()
            throw e
        }
        dataChannel = channel
        view.onDrawn = drawn
    }

    override fun createOffer(onSdp: (sdp: String) -> Unit, onError: (reason: String) -> Unit) {
        pc.createOffer(object : Sdp() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                if (closed.get()) return
                pc.setLocalDescription(object : Sdp() {
                    override fun onSetSuccess() = onSdp(sdp.description)
                    override fun onSetFailure(error: String?) = onError("setLocalDescription: ${error.orEmpty()}")
                }, sdp)
            }

            override fun onCreateFailure(error: String?) = onError("createOffer: ${error.orEmpty()}")
        }, MediaConstraints())
    }

    override fun setRemoteAnswer(sdp: String, onDone: () -> Unit, onError: (reason: String) -> Unit) {
        if (closed.get()) return
        pc.setRemoteDescription(object : Sdp() {
            override fun onSetSuccess() {
                if (closed.get()) return
                val sends = soundChannel?.currentDirection
                if (audible) {
                    val sound = sends == RtpTransceiver.RtpTransceiverDirection.RECV_ONLY || sends == RtpTransceiver.RtpTransceiverDirection.SEND_RECV
                    scheduler.post {
                        if (!closed.get()) {
                            sendsSound = sound
                            onSound(sound)
                            updateSpeaker()
                        }
                    }
                }
                val audio = audioChannel
                if (audio != null && audio.currentDirection != RtpTransceiver.RtpTransceiverDirection.SEND_RECV &&
                    audio.currentDirection != RtpTransceiver.RtpTransceiverDirection.SEND_ONLY
                ) onError("Camera did not accept return audio") else onDone()
            }
            override fun onSetFailure(error: String?) = onError(error.orEmpty())
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    override fun addRemoteCandidate(candidate: IceCandidateInit) {
        if (closed.get() || candidate.candidate.isEmpty()) return
        // HA's frontend: a candidate with neither mid nor index is for mid "0". libwebrtc finds the section by mid
        // when it has one, and by index otherwise.
        val mid = candidate.sdpMid ?: if (candidate.sdpMLineIndex == null) "0" else ""
        pc.addIceCandidate(IceCandidate(mid, candidate.sdpMLineIndex ?: 0, candidate.candidate))
    }

    override fun setReceiving(receiving: Boolean) {
        if (closed.get()) return
        this.receiving = receiving
        video?.setEnabled(receiving)
        updateSpeaker()
    }

    /** Silences the sound, or plays it again, on the connection there is. Nothing for a peer that never plays it. */
    override fun setMuted(muted: Boolean) {
        if (closed.get() || !audible || silent == muted) return
        silent = muted
        updateSpeaker()
    }

    private fun updateSpeaker() = speaker.request(sendsSound && receiving && !silent)

    private fun play(enabled: Boolean) {
        if (heard == enabled) return
        heard = enabled
        soundChannel?.receiver?.track()?.setEnabled(heard)
        playout.change(heard, pc::setAudioPlayout)
    }

    override fun replaceMicrophone(enabled: Boolean): Boolean {
        val out = audioChannel?.sender ?: return false
        if (!enabled) {
            pc.setAudioRecording(false)
            if (!out.setTrack(null, false)) return false
            recorder?.release()
            recorder = null
            return true
        }
        val input = WebRtcRuntime.Recorder(events as MicrophoneEvents)
        if (!input.claim()) return false
        recorder = input
        return attach(out)
    }

    private fun attach(out: RtpSender): Boolean {
        // The sender takes ownership on success. Swapping to null or disposing the peer releases the track.
        // The native track keeps its own reference to the source.
        val source = factory.createAudioSource(MediaConstraints())
        try {
            val track = factory.createAudioTrack("camera-microphone", source)
            var attached = false
            try {
                attached = out.setTrack(track, true)
                if (attached) recording.attached()
                return attached
            } finally {
                if (!attached) track.dispose()
            }
        } finally {
            source.dispose()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        if (view.onDrawn === drawn) view.onDrawn = null
        runCatching { video?.removeSink(frames) }
        dataChannel?.let { runCatching { it.unregisterObserver() }; runCatching { it.dispose() } }
        // Closes the connection and frees its transceivers and tracks.
        disposeConnection()
    }

    private fun disposeConnection() {
        try {
            speaker.cancel()
            if (joined) playout.leave(heard, pc::setAudioPlayout)
            joined = false
            recording.dispose(recorder != null, pc::dispose)
        } finally {
            recorder?.release()
            recorder = null
        }
    }

    private inner class Observer : PeerConnection.Observer {
        override fun onIceCandidate(candidate: IceCandidate) {
            if (closed.get()) return
            events.onLocalCandidate(IceCandidateInit(candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex))
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            if (closed.get()) return
            events.onConnectionState(
                when (newState) {
                    PeerConnection.PeerConnectionState.NEW -> PeerState.NEW
                    PeerConnection.PeerConnectionState.CONNECTING -> PeerState.CONNECTING
                    PeerConnection.PeerConnectionState.CONNECTED -> PeerState.CONNECTED
                    PeerConnection.PeerConnectionState.DISCONNECTED -> PeerState.DISCONNECTED
                    PeerConnection.PeerConnectionState.FAILED -> PeerState.FAILED
                    PeerConnection.PeerConnectionState.CLOSED -> PeerState.CLOSED
                },
            )
        }

        override fun onSignalingChange(state: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        // A channel the camera opens isn't used. Its Java wrapper holds a native reference of its own: let it go now
        // (the connection keeps the channel itself).
        override fun onDataChannel(channel: DataChannel) {
            runCatching { channel.dispose() }
        }
        // The offer is made once the transceivers are in; later renegotiation isn't needed for receiving.
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {}
    }

    private open class Sdp : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }
}

/** A sender that owns the shared input must silence it before libwebrtc disposes the peer. */
internal class PeerRecording(private val setAudioRecording: (Boolean) -> Unit) {
    fun attached() = setAudioRecording(true)

    fun dispose(ownsInput: Boolean, disposePeer: () -> Unit) {
        if (ownsInput) runCatching { setAudioRecording(false) }
        disposePeer()
    }
}
