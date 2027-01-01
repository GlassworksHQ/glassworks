package dev.glassworks.hawebrtc

import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** Return audio from the player to a camera. [FAILED] leaves video playing without a microphone. */
public enum class MicrophoneState { OFF, CONNECTING, ON, FAILED }

/** A peer with a negotiated sendrecv audio transceiver. Stop releases the track, leaving the sender for reuse. */
internal interface MicrophonePeer : WebRtcPeer {
    fun replaceMicrophone(enabled: Boolean): Boolean
}

/** A peer whose sound [HaWebRtcPlayer.muted] switches. */
internal interface PlayerPeer : MicrophonePeer {
    fun setMuted(muted: Boolean)
}

internal interface MicrophoneEvents {
    fun onRecordingError()
    fun onLevel(level: Float)
}

/** HA common/audio/watch-audio-level.ts. Scale its per-frame decay to the duration of a PCM16 block. */
internal class MicrophoneMeter(private val report: (Float) -> Unit) {
    private var level = 0.0
    private var last = -1

    fun samples(data: ByteArray, sampleRate: Int, channels: Int) {
        val count = data.size / 2
        if (count == 0 || sampleRate <= 0 || channels <= 0) return
        var sum = 0.0
        for (i in 0 until count) {
            val sample = (data[i * 2].toInt() and 255) or (data[i * 2 + 1].toInt() shl 8)
            sum += sample.toDouble() * sample
        }
        val db = 10 * log10(sum / count / (32768.0 * 32768.0))
        val frames = 60.0 * count / sampleRate / channels
        level = maxOf(((db + 60) / 50).coerceIn(0.0, 1.0), level * 0.95.pow(frames))
        val next = (level * 20).roundToInt()
        if (last != next) {
            last = next
            report(next / 20f)
        }
    }
}
