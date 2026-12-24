/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.sleepsounds

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread

/** Where the samples go: Android's media stream on a panel, a list in a test. */
internal interface Speaker : AutoCloseable {
    /** Plays [samples], waiting while the buffer is full. False when it can't any more. */
    fun write(samples: ShortArray): Boolean

    /** How many samples it can hold that nobody has heard yet. */
    val buffered: Int get() = 0
}

internal class MediaSpeaker(rate: Int) : Speaker {
    private val track = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        // Half a second: nothing here has to be quick, and a busy panel shouldn't make it stutter.
        .setBufferSizeInBytes(maxOf(rate, AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)))
        .build()

    init {
        try { track.play() } catch (e: IllegalStateException) { track.release(); throw e }
    }

    override val buffered get() = track.bufferSizeInFrames
    override fun write(samples: ShortArray) = track.write(samples, 0, samples.size) == samples.size
    override fun close() {
        try {
            track.pause()
            track.flush()
        } finally {
            track.release()
        }
    }
}

/**
 * Plays one [Sound] on a thread of its own, fading it in, following [level], and fading it out: over a second when it's
 * stopped, or over the last [SLOW_FADE_S] seconds of its time.
 */
internal class Player(
    private val sound: Sound,
    /** How long to play, in seconds, or 0 for no end. */
    seconds: Int,
    /** How loud now, 0 to 1. Read a few times a second. */
    private val level: () -> Float,
    private val open: (rate: Int) -> Speaker = ::MediaSpeaker,
    /** Runs on the player's thread once it's silent and the speaker is closed. */
    private val ended: (End) -> Unit,
) {
    /** Why it fell silent. */
    enum class End { STOPPED, TIME, FAILED }

    @Volatile private var stopping = false
    @Volatile private var cut = false
    private val total = seconds.toLong() * RATE
    private val worker = thread(start = false, name = "sleep-sounds", isDaemon = true, block = ::play)

    fun start() = worker.start()

    /** Fades out and ends. Returns at once. */
    fun stop() { stopping = true }

    /** Ends without a fade, within a tenth of a second, and waits for that: a shard that's stopping leaves no thread behind, and can't keep the panel waiting. */
    fun end(ms: Long) {
        cut = true
        stopping = true
        worker.join(ms)
    }

    private fun play() {
        var played = 0L
        var end = End.FAILED
        try {
            open(RATE).use { out ->
                val samples = ShortArray(RATE / 10)
                // Now, and how much each sample moves it: a volume that jumps clicks.
                var gain = 0f
                // Silence written since the fade. Closing drops what the speaker still holds, so the fade has to be out of it.
                var silent = 0
                while (!cut) {
                    val left = if (total == 0L) Long.MAX_VALUE else total - played
                    if (left <= 0) { end = End.TIME; break }
                    if (stopping && gain == 0f) {
                        if (played == 0L || silent >= out.buffered) break
                        silent += samples.size
                    }
                    val goal = if (stopping) 0f else level().coerceIn(0f, 1f) * minOf(1f, left / (SLOW_FADE_S * RATE).toFloat())
                    val step = 1f / RATE
                    for (n in samples.indices) {
                        gain = if (gain < goal) minOf(goal, gain + step) else maxOf(goal, gain - step)
                        samples[n] = (sound.next() * gain * Short.MAX_VALUE).toInt().toShort()
                    }
                    if (!out.write(samples)) break
                    played += samples.size
                }
            }
        } catch (e: RuntimeException) {
            // Android has no output to give, or took it away: what its audio throws depends on the device.
            android.util.Log.w("SleepSounds", "The sound stopped", e)
        } finally {
            // However it went, one that was told to stop has stopped.
            ended(if (stopping) End.STOPPED else end)
        }
    }

    companion object {
        /** Enough for noise, and half the work of music's rate on a slow panel. */
        const val RATE = 24_000
        const val SLOW_FADE_S = 60
    }
}
