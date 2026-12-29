package dev.glassworks.hawebrtc

import android.media.AudioManager
import android.media.AudioTrack

/** Check the media output off the player and native signaling threads, only when sound is requested.
 * Android can block indefinitely. Honor a late reply only while the same request is still active. */
internal class Speaker(
    private val scheduler: StreamScheduler,
    private val play: (Boolean) -> Unit,
    private val checks: SharedPreparation<Boolean> = shared,
    private val available: () -> Boolean = { AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) > 0 },
) {
    private var request: StreamScheduler.Cancellable? = null
    private var generation = 0

    fun request(enabled: Boolean) {
        cancel()
        if (!enabled) return play(false)
        val run = generation
        request = checks.start(available) { result ->
            scheduler.post {
                if (generation != run) return@post
                cancel()
                if (result.getOrDefault(false)) play(true)
            }
        }
    }

    fun cancel() {
        generation++
        request?.cancel()
        request = null
    }

    private companion object {
        val shared = SharedPreparation<Boolean>(SharedPreparation.worker("ha-webrtc-speaker"))
    }
}
