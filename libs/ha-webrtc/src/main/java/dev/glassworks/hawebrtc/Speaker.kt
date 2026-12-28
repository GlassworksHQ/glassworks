package dev.glassworks.hawebrtc

import android.media.AudioManager
import android.media.AudioTrack

/** Check the media output off the player and native signaling threads, only when sound is requested.
 * Android can block indefinitely. A late reply must never unmute a hidden or closed camera. */
internal class Speaker(
    private val scheduler: StreamScheduler,
    private val play: (Boolean) -> Unit,
    private val checks: SharedPreparation<Boolean> = shared,
    private val available: () -> Boolean = { AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) > 0 },
) {
    private var request: StreamScheduler.Cancellable? = null
    private var deadline: StreamScheduler.Cancellable? = null
    private var generation = 0

    fun request(enabled: Boolean) {
        cancel()
        if (!enabled) return play(false)
        val run = generation
        val until = scheduler.nowMs() + TIMEOUT_MS
        deadline = scheduler.postDelayed(TIMEOUT_MS) { cancel() }
        request = checks.start(available) { result ->
            scheduler.post {
                if (generation != run) return@post
                cancel()
                if (scheduler.nowMs() < until && result.getOrDefault(false)) play(true)
            }
        }
    }

    fun cancel() {
        generation++
        request?.cancel()
        request = null
        deadline?.cancel()
        deadline = null
    }

    private companion object {
        // A single output-rate lookup gets the same allowance as a cold factory. Video never waits.
        const val TIMEOUT_MS = 500L
        val shared = SharedPreparation<Boolean>(SharedPreparation.worker("ha-webrtc-speaker"))
    }
}
