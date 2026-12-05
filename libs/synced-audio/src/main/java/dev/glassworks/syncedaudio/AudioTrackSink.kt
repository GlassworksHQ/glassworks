package dev.glassworks.syncedaudio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack

/**
 * The output under an [AudioTrackSink]: an [AudioTrack] on a device ([openAudioTrack]), a fake in
 * tests. Interleaved 16-bit samples.
 */
public interface PcmTrack {
    /** Blocking write of [samples] samples; returns how many were written, or ≤ 0 on an error. */
    public fun write(buf: ShortArray, samples: Int): Int

    /** Like [AudioSink.timestamp]. */
    public fun timestamp(out: LongArray): Boolean

    /** A gain from 0 to 1. Called from any thread, also while another thread writes. */
    public fun setVolume(gain: Float)

    /** Stops the output, drops what it still holds and frees it. */
    public fun release()
}

/**
 * A playing [AudioTrack] (USAGE_MEDIA, PCM 16-bit, streaming, ~100 ms buffer) at [gain]. Creating
 * one is the call that can block (`AudioTrack.Builder.build()`).
 */
public fun openAudioTrack(sampleRate: Int, channels: Int, gain: Float): PcmTrack {
    val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
    val enc = AudioFormat.ENCODING_PCM_16BIT
    val frame = 2 * channels
    val minBuf = AudioTrack.getMinBufferSize(sampleRate, mask, enc)
    val bytes = (maxOf(minBuf, sampleRate * frame / 10) + frame - 1) / frame * frame
    val t = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setEncoding(enc).setChannelMask(mask).build())
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(bytes)
        .build()
    t.setVolume(gain)
    t.play()
    SaLog.i("AudioTrack open: $sampleRate Hz, $channels ch, buffer ${bytes / frame} frames (min ${minBuf / frame}), latency hint ${bytes * 1000 / (frame * sampleRate)} ms")
    return object : PcmTrack {
        private val at = AudioTimestamp()
        override fun write(buf: ShortArray, samples: Int) = t.write(buf, 0, samples, AudioTrack.WRITE_BLOCKING)
        override fun timestamp(out: LongArray): Boolean {
            if (!t.getTimestamp(at)) return false
            out[0] = at.framePosition
            out[1] = at.nanoTime
            return true
        }
        // Can race the audio thread's release (a gain change from another thread): nothing to set then.
        override fun setVolume(gain: Float) { try { t.setVolume(gain) } catch (_: IllegalStateException) {} }
        override fun release() {
            try { t.pause(); t.flush() } catch (_: IllegalStateException) {}
            t.release()
        }
    }
}

/**
 * An [AudioSink] on one [PcmTrack] at a time, from [newTrack] (an [AudioTrack] by default). Like any
 * sink it serves one run: make a new one per run.
 */
public class AudioTrackSink(
    private val newTrack: (sampleRate: Int, channels: Int, gain: Float) -> PcmTrack = ::openAudioTrack,
) : AudioSink {
    /** Guards publishing [track] and [gain] together, so no gain change is lost; never held while a track is created. */
    private val lock = Any()
    @Volatile private var track: PcmTrack? = null
    private var gain = 1f
    private var channels = 2

    override fun open(sampleRate: Int, channels: Int) {
        close()
        this.channels = channels
        val t = newTrack(sampleRate, channels, synchronized(lock) { gain })
        // A gain change while the track was being created found no track: apply the latest now.
        synchronized(lock) { track = t; t.setVolume(gain) }
    }

    override fun write(buf: ShortArray, frames: Int): Int {
        val t = track ?: return 0
        val n = t.write(buf, frames * channels)
        // An error (a dead track, say) stays negative, so the scheduler replaces the track instead of retrying it.
        return if (n < 0) n else n / channels
    }

    override fun timestamp(out: LongArray): Boolean = track?.timestamp(out) ?: false

    override fun setGain(gain: Float) {
        synchronized(lock) {
            this.gain = gain
            track?.setVolume(gain)
        }
    }

    override fun close() {
        val t = synchronized(lock) { track.also { track = null } } ?: return
        t.release()
    }
}

/** The library's log, under `Glassworks.SyncedAudio`; standard output in JVM tests. */
internal object SaLog {
    private const val TAG = "Glassworks.SyncedAudio"
    private val onAndroid = System.getProperty("java.vendor")?.contains("Android") == true
    fun i(msg: String) = if (onAndroid) { android.util.Log.i(TAG, msg); Unit } else println("I/$TAG: $msg")
}
