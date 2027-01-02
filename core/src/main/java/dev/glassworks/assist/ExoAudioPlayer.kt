/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.assist

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import dev.glassworks.OpenDecoders
import dev.glassworks.device.UrlPlayer
import dev.glassworks.freeDecoders

/**
 * Streams HTTP audio (mp3/flac/aac/ogg/wav, finite or endless) with Media3 ExoPlayer.
 *
 * Why not android.media.MediaPlayer: on this panel it is backed by Allwinner's CedarX player in
 * mediaserver, whose HTTP stack aborts (`FORTIFY: FD_SET: file descriptor >= FD_SETSIZE` in
 * libcdx_base). ExoPlayer fetches over HTTP in-process (Java) and decodes with MediaCodec, so it
 * streams endless sources too (Music Assistant flow mode, radio) and starts TTS sooner.
 *
 * All ExoPlayer calls run on this player's own looper thread. The ExoPlayer, with a playback thread of its own, is
 * built on first use or by [warmUp]: a device that only comes and goes starts none (#3445).
 */
class ExoAudioPlayer(context: Context, name: String, private val usage: Int) : UrlPlayer {

    private val thread = HandlerThread("exo-$name").apply { start() }
    private val handler = Handler(thread.looper)
    private val app = context.applicationContext

    // Player thread only.
    private val playerOnce: Lazy<ExoPlayer> = lazy(LazyThreadSafetyMode.NONE) { build() }
    private val player: ExoPlayer by playerOnce
    private var onDone: ((Boolean) -> Unit)? = null
    /** [finish] stops what plays: what the player says meanwhile is neither paused nor over. */
    private var finishing = false
    /** Set by [release]: a task queued behind it still runs ([HandlerThread.quitSafely]), and must not build a player. */
    private var released = false
    /** While something is loaded: an idle player holds no decoder. */
    private var open: AutoCloseable? = null

    private val stateLock = Any()
    private var stateGen = 0
    /** Generation of the playback currently active on the player thread. */
    private var playerGen = 0

    @Volatile var isPlaying = false; private set
    @Volatile var isPaused = false; private set
    /** Playing, or connecting/buffering with [Player.getPlayWhenReady] true. */
    @Volatile var isActive = false; private set
    @Volatile private var volume = 1f

    /** Fired (on the player thread) whenever playing/paused changes. */
    @Volatile var onStateChanged: (() -> Unit)? = null

    /** Whether the ExoPlayer was built. Any thread may ask; only the player thread builds it. */
    internal val built: Boolean get() = playerOnce.isInitialized()

    private fun build(): ExoPlayer {
        val player = ExoPlayer.Builder(app)
            .setLooper(thread.looper)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usage)
                    .setContentType(
                        if (usage == C.USAGE_MEDIA) C.AUDIO_CONTENT_TYPE_MUSIC else C.AUDIO_CONTENT_TYPE_SPEECH
                    )
                    .build(),
                /* handleAudioFocus = */ false,
            )
            .build()
        player.volume = volume
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                if (finishing) return
                val state = player.playbackState
                val loaded = state != Player.STATE_IDLE && state != Player.STATE_ENDED
                val paused = !playing && loaded && !player.playWhenReady
                setState(playing, paused, active = loaded && player.playWhenReady)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) finish(true)
                else if (state == Player.STATE_READY && !player.playWhenReady) {
                    setState(playing = false, paused = true, active = false)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                // The URI and exception chain can both contain a signed media address.
                VoiceLog.w("Playback failed (${error.errorCodeName})")
                finish(false)
            }
        })
        return player
    }

    /** Builds the player ahead of its first sound, so that sound starts no later for it. */
    fun warmUp() {
        handler.post { if (!released) player }
    }

    override fun play(urls: List<String>, onDone: (Boolean) -> Unit) {
        val gen = synchronized(stateLock) {
            isActive = urls.isNotEmpty()
            ++stateGen
        }
        handler.post {
            playerGen = gen
            if (released) { clearActiveIfCurrent(gen); onDone(false); return@post }
            finish(false, clearActive = urls.isEmpty())
            if (urls.isEmpty()) { clearActiveIfCurrent(gen); onDone(true); return@post }
            this.onDone = onDone
            player.setMediaItems(urls.map { MediaItem.fromUri(it) })
            opens()
            player.prepare()
            player.playWhenReady = true
            setState(playing = false, paused = false, active = true)
        }
    }

    /** Appends to the queue (starts playing if idle). */
    fun enqueue(url: String) {
        val gen = synchronized(stateLock) {
            if (!isPaused) isActive = true
            ++stateGen
        }
        handler.post {
            playerGen = gen
            if (released) { clearActiveIfCurrent(gen); return@post }
            player.addMediaItem(MediaItem.fromUri(url))
            if (player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED) {
                opens()
                player.prepare()
                player.playWhenReady = true
                setState(playing = false, paused = false, active = true)
            } else {
                synchronized(stateLock) { if (playerGen == stateGen) isActive = player.playWhenReady }
            }
        }
    }

    override fun stop() {
        val gen = synchronized(stateLock) {
            isActive = false
            ++stateGen
        }
        handler.post {
            playerGen = gen
            finish(false)
        }
    }

    fun pause() {
        val gen = synchronized(stateLock) {
            isActive = false
            ++stateGen
        }
        handler.post {
            playerGen = gen
            if (built && player.playWhenReady && player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED) {
                player.playWhenReady = false
                setState(playing = false, paused = true, active = false)
            } else {
                clearActiveIfCurrent(gen)
            }
        }
    }

    fun resume() {
        val gen = synchronized(stateLock) {
            if (isPaused) isActive = true
            ++stateGen
        }
        handler.post {
            playerGen = gen
            if (built && isPaused && player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED) {
                player.playWhenReady = true
                setState(playing = player.isPlaying, paused = false, active = true)
            } else {
                synchronized(stateLock) {
                    if (playerGen == stateGen) {
                        isActive = built && player.playWhenReady &&
                            player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
                    }
                }
            }
        }
    }

    /** 0..1, applied immediately. */
    fun setVolume(v: Float) {
        volume = v.coerceIn(0f, 1f)
        handler.post { if (built) player.volume = volume }
    }

    fun release() {
        handler.post {
            finish(false)
            released = true
            if (built) player.release()
            thread.quitSafely()
        }
    }

    /** A new entry each time: the last one is over once the app has asked for it. */
    private fun opens() {
        val was = open
        // Released meanwhile, or its thread gone: [finish] has asked already, and closes this once the decoder is free.
        open = OpenDecoders.opened("audio") { done -> handler.post { if (!released) player.freeDecoders(done) } }
        was?.close()
    }

    private fun clearActiveIfCurrent(gen: Int) {
        synchronized(stateLock) { if (gen == stateGen) isActive = false }
    }

    private fun setState(playing: Boolean, paused: Boolean, active: Boolean) {
        synchronized(stateLock) { if (playerGen == stateGen) isActive = active }
        if (playing == isPlaying && paused == isPaused) return
        isPlaying = playing
        isPaused = paused
        try { onStateChanged?.invoke() } catch (_: Exception) {}
    }

    private fun finish(ok: Boolean, clearActive: Boolean = true) {
        if (built && (player.mediaItemCount > 0 || player.playbackState != Player.STATE_IDLE)) {
            val was = open
            open = null
            finishing = true
            player.playWhenReady = false
            player.freeDecoders { was?.close() } // stops it
            player.clearMediaItems()
            finishing = false
        }
        if (clearActive) {
            setState(playing = false, paused = false, active = false)
        } else if (isPlaying || isPaused) {
            isPlaying = false
            isPaused = false
            try { onStateChanged?.invoke() } catch (_: Exception) {}
        }
        val cb = onDone
        onDone = null
        try { cb?.invoke(ok) } catch (e: Exception) {
            VoiceLog.w("onDone failed (${e.javaClass.simpleName}) ${e.stackTrace.take(3).joinToString()}")
        }
    }
}
