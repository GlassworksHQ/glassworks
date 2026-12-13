package dev.glassworks.hawebrtc

/** Return audio from the player to a camera. [FAILED] leaves video playing without a microphone. */
public enum class MicrophoneState { OFF, CONNECTING, ON, FAILED }

/** A peer with a negotiated sendrecv audio transceiver. Stop releases the track, leaving the sender for reuse. */
internal interface MicrophonePeer : WebRtcPeer {
    fun replaceMicrophone(enabled: Boolean): Boolean
}

internal interface MicrophoneEvents {
    fun onRecordingError()
    fun onLevel(level: Float)
}

internal class MicrophoneMeter(private val report: (Float) -> Unit) {
    fun samples(data: ByteArray, sampleRate: Int, channels: Int) {}
}
