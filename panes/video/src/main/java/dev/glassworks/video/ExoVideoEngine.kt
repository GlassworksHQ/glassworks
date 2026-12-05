/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.content.Context
import android.os.Looper
import android.view.SurfaceView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/**
 * [VideoEngine] on Media3 ExoPlayer, the player the core's audio already uses: it fetches over HTTP in the app
 * (not Allwinner's CedarX, which fails on the S1) and decodes with MediaCodec. Progressive files and HLS play.
 *
 * The player is made on the first [load] and kept until [release]; [stop] frees the stream and its decoders.
 * Main thread only.
 */
class ExoVideoEngine(context: Context, private val userAgent: String) : VideoEngine {
    private val app = context.applicationContext
    private var player: ExoPlayer? = null
    private var surface: SurfaceView? = null
    private var gain = 1f

    override var listener: VideoEngine.Listener? = null

    private val events = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = report(player)

        override fun onPlayerError(error: PlaybackException) {
            val p = player ?: return
            // A live stream that fell behind its window starts again at the live edge, as every player does.
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                p.seekToDefaultPosition()
                p.prepare()
                return
            }
            listener?.failed(words(error), detail(error))
        }
    }

    private fun player(): ExoPlayer = player ?: run {
        check(Looper.myLooper() == Looper.getMainLooper()) { "the video engine runs on the main thread" }
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true) // a plain-http link that moved to https still plays
            .setConnectTimeoutMs(CONNECT_MS)
            .setReadTimeoutMs(READ_MS)
        ExoPlayer.Builder(app)
            .setLooper(Looper.getMainLooper())
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(app, http)))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ false, // the panel arbitrates its own speaker (SpeakerClaimed)
            )
            .build()
            .also { p ->
                p.addListener(events)
                p.volume = gain
                surface?.let(p::setVideoSurfaceView)
                player = p
            }
    }

    override fun load(url: String, startMs: Long) {
        val p = player()
        p.setPlaybackSpeed(1f)
        p.setMediaItem(MediaItem.fromUri(url), startMs)
        p.playWhenReady = true
        p.prepare()
    }

    override fun play() { player?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } }
    override fun pause() { player?.pause() }
    override fun seekTo(ms: Long) { player?.seekTo(ms) }
    override fun setSpeed(speed: Float) { player?.setPlaybackSpeed(speed) }

    override fun setGain(gain: Float) {
        this.gain = gain.coerceIn(0f, 1f)
        player?.volume = this.gain
    }

    override fun stop() {
        player?.run { stop(); clearMediaItems() }
    }

    /** Lets go of the player itself (the pane stopped). */
    fun release() {
        player?.run { removeListener(events); release() }
        player = null
    }

    override fun positionMs(): Long = player?.currentPosition ?: 0
    override fun bufferedMs(): Long = player?.bufferedPosition ?: 0

    override fun attach(view: SurfaceView?) {
        val old = surface
        if (old === view) return
        surface = view
        player?.let { p -> if (old != null && old !== view) p.clearVideoSurfaceView(old); view?.let(p::setVideoSurfaceView) }
    }

    private fun report(p: Player) {
        val tracks = p.currentTracks
        val size = p.videoSize
        val live = p.isCurrentMediaItemLive
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: -1
        listener?.changed(VideoEngine.Snapshot(
            playWhenReady = p.playWhenReady,
            ready = p.playbackState == Player.STATE_READY,
            buffering = p.playbackState == Player.STATE_BUFFERING,
            ended = p.playbackState == Player.STATE_ENDED,
            durationMs = duration,
            // A stream with no length is live too (an endless radio or camera stream with no live flag).
            live = live || (p.playbackState == Player.STATE_READY && duration < 0),
            seekable = p.isCurrentMediaItemSeekable,
            hasVideo = if (tracks.isEmpty) null else tracks.containsType(C.TRACK_TYPE_VIDEO),
            width = (size.width * size.pixelWidthHeightRatio).toInt(),
            height = size.height,
        ))
    }

    companion object {
        const val CONNECT_MS = 10_000
        const val READ_MS = 15_000

        /** The error screen's sentence for [e]. */
        fun words(e: PlaybackException): String {
            val status = (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            return when (e.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "The panel couldn't reach the link."
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> when (status) {
                    401, 403 -> "The server refused the link."
                    404, 410 -> "There's nothing at that link."
                    else -> "The server couldn't send it."
                }
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "There's nothing at that link."
                PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> "The panel only plays this over https."
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> "That link isn't a video or audio file the panel can play."
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> "This panel can't decode it. A smaller H.264 video may play."
                else -> "It stopped with an error."
            }
        }

        /** The small print: the player's error name, and the HTTP status when there is one. */
        fun detail(e: PlaybackException): String {
            val status = (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            return listOfNotNull(e.errorCodeName, status?.let { "HTTP $it" }).joinToString(" · ")
        }
    }
}
