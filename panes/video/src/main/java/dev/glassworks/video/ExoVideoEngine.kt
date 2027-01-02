/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import android.content.Context
import android.os.Looper
import android.view.SurfaceView
import android.view.View
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import dev.glassworks.OpenDecoders
import dev.glassworks.freeDecoders
import dev.glassworks.releaseThen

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
    /** While a video is loaded ([OpenDecoders]). */
    private var open: AutoCloseable? = null
    private var http: DefaultHttpDataSource.Factory? = null
    private var surface: View? = null
    private var master = 1f
    private var stream = 1f
    private var ducked = false
    /** Live-window recoveries since the stream last played: a broken live manifest fails instead of looping. */
    private var recoveries = 0
    /** The item turned out live (no length once ready): it stays live while it buffers. */
    private var liveSeen = false

    override var listener: VideoEngine.Listener? = null

    private val events = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            (surface as? VideoTexture)?.rendered()
        }

        override fun onSurfaceSizeChanged(width: Int, height: Int) {
            // Media3 owns the SurfaceTextureListener and reports 0 x 0 when Android destroys the texture.
            if (width == 0 && height == 0) (surface as? VideoTexture)?.lost()
        }

        override fun onEvents(player: Player, events: Player.Events) = report(player)

        override fun onPlayerError(error: PlaybackException) {
            val p = player ?: return
            // A live stream that fell behind its window starts again at the live edge, as every player does.
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW && recoveries < MAX_RECOVERIES) {
                recoveries++
                p.seekToDefaultPosition()
                p.prepare()
                return
            }
            listener?.failed(problem(error), detail(error))
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun player(): ExoPlayer = player ?: run {
        check(Looper.myLooper() == Looper.getMainLooper()) { "the video engine runs on the main thread" }
        val http = DefaultHttpDataSource.Factory().also { this.http = it }
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true) // a plain-http link that moved to https still plays
            .setConnectTimeoutMs(CONNECT_MS)
            .setReadTimeoutMs(READ_MS)
        ExoPlayer.Builder(app)
            .setLooper(Looper.getMainLooper())
            // HTTP only, never DefaultDataSource: a playlist from a sender on the network could name file:// or
            // content:// segments, and nothing here may read the panel's own files.
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ false, // the panel arbitrates its own speaker (SpeakerClaimed)
            )
            .build()
            .also { p ->
                p.addListener(events)
                p.volume = volume()
                p.output(surface)
                player = p
            }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    override fun load(url: String, startMs: Long, headers: Map<String, String>, mimeType: String?, initialGain: Float) {
        val p = player()
        http?.setDefaultRequestProperties(headers)
        recoveries = 0
        liveSeen = false
        // No start: the media's own default position, which for a live stream is its live edge (0 would be its oldest part).
        // A sender's HLS link may not end in .m3u8: its MIME type says what it is.
        val item = MediaItem.Builder().setUri(url).apply { mediaMime(mimeType)?.let(::setMimeType) }.build()
        // Mute before switching a running player. Restore sound only after replacing the old item.
        if (initialGain == 0f) p.volume = 0f
        // A type no module here plays (DASH, RTSP) throws while the source is made: report it, never crash the looper.
        try {
            if (startMs > 0) p.setMediaItem(item, startMs) else p.setMediaItem(item)
        } catch (e: RuntimeException) {
            listener?.failed(VideoProblem.UNSUPPORTED, e.javaClass.simpleName)
            return
        }
        stream = initialGain
        p.volume = volume()
        p.setPlaybackSpeed(1f)
        opens(p)
        p.playWhenReady = true
        p.prepare()
    }

    /** A new entry each time: the last one is over once the app has asked for it. */
    private fun opens(p: ExoPlayer) {
        val was = open
        open = OpenDecoders.opened("video") { done -> p.freeDecoders(done) }
        was?.close()
    }

    override fun play() {
        val p = player ?: return
        if (p.playbackState == Player.STATE_IDLE) {
            if (p.mediaItemCount > 0) opens(p)
            p.prepare()
        }
        p.play()
    }
    override fun pause() { player?.pause() }
    override fun seekTo(ms: Long) { player?.seekTo(ms) }
    override fun toLive() { player?.run { if (isCurrentMediaItemLive) seekToDefaultPosition() } }
    override fun setSpeed(speed: Float) { player?.setPlaybackSpeed(speed) }

    override fun setMasterGain(gain: Float) { master = gain.coerceIn(0f, 1f); player?.volume = volume() }
    override fun setStreamGain(gain: Float) { stream = gain.coerceIn(0f, 1f); player?.volume = volume() }
    override fun setDucked(ducked: Boolean) { this.ducked = ducked; player?.volume = volume() }

    private fun volume() = master * stream * if (ducked) DUCKED else 1f

    override fun stop() {
        val was = open
        open = null
        player?.run { freeDecoders { was?.close() }; clearMediaItems() } // stops it
    }

    /** Lets go of the player itself (the pane stopped). */
    fun release() {
        val p = player
        val was = open
        player = null
        open = null
        if (p == null) {
            was?.close()
            return
        }
        p.removeListener(events)
        p.releaseThen { was?.close() }
    }

    override fun positionMs(): Long = player?.currentPosition ?: 0
    override fun bufferedMs(): Long = player?.bufferedPosition ?: 0

    override fun attach(view: View?) {
        if (surface === view) return
        val hadPicture = (surface as? VideoTexture)?.hasPicture == true
        surface = view
        player?.output(view)
        // Replacing an activity's output needn't change its size, so there may be no size event.
        if (hadPicture) player?.let(::report)
    }

    private fun ExoPlayer.output(view: View?) {
        when (view) {
            is SurfaceView -> setVideoSurfaceView(view)
            is VideoTexture -> setVideoTextureView(view)
            null -> clearVideoSurface()
        }
    }

    private fun report(p: Player) {
        val tracks = p.currentTracks
        val size = p.videoSize
        val ready = p.playbackState == Player.STATE_READY
        val duration = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: -1
        if (ready) recoveries = 0
        // A stream with no length is live too (an endless radio or camera stream with no live flag), and stays so.
        if (p.isCurrentMediaItemLive || (ready && duration < 0)) liveSeen = true
        listener?.changed(VideoEngine.Snapshot(
            playWhenReady = p.playWhenReady,
            ready = p.playbackState == Player.STATE_READY,
            buffering = p.playbackState == Player.STATE_BUFFERING,
            ended = p.playbackState == Player.STATE_ENDED,
            durationMs = duration,
            // A stream with no length is live too (an endless radio or camera stream with no live flag).
            live = liveSeen,
            seekable = p.isCurrentMediaItemSeekable,
            // Once ready, whether a picture track is actually playing (an audio-only HLS rendition lists none it plays).
            hasVideo = if (tracks.isEmpty) null else if (ready) tracks.isTypeSelected(C.TRACK_TYPE_VIDEO) else tracks.containsType(C.TRACK_TYPE_VIDEO),
            width = (size.width * size.pixelWidthHeightRatio).toInt(),
            height = size.height,
            pictureGeneration = (surface as? VideoTexture)?.takeIf { it.hasPicture }?.generation,
        ))
    }

    companion object {
        const val CONNECT_MS = 10_000
        const val READ_MS = 15_000

        /**
         * The Media3 MIME type for a sender's [container], when the link alone may not tell: an HLS playlist at a URL
         * without `.m3u8`. Null for the rest, which Media3 recognises from the stream itself.
         */
        fun mediaMime(container: String?): String? = when (container?.substringBefore(';')?.trim()?.lowercase()) {
            "application/x-mpegurl", "application/vnd.apple.mpegurl", "audio/mpegurl", "audio/x-mpegurl" -> MimeTypes.APPLICATION_M3U8
            else -> null
        }
        const val MAX_RECOVERIES = 3
        val UNSUPPORTED = VideoProblem.UNSUPPORTED.english
        /** The level the picture's sound drops to while voice, an announcement or a sound holds the speaker. */
        const val DUCKED = 0.15f

        /** The error screen's sentence for [e]. */
        fun words(e: PlaybackException): String = problem(e).english

        private fun problem(e: PlaybackException): VideoProblem {
            val status = (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            return when (e.errorCode) {
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> VideoProblem.UNREACHABLE
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> when (status) {
                    401, 403 -> VideoProblem.REFUSED
                    404, 410 -> VideoProblem.MISSING
                    else -> VideoProblem.SERVER
                }
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> VideoProblem.MISSING
                PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED -> VideoProblem.HTTPS
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> VideoProblem.FORMAT
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> VideoProblem.DECODE
                else -> VideoProblem.STOPPED
            }
        }

        /** The small print: the player's error name, and the HTTP status when there is one. */
        fun detail(e: PlaybackException): String {
            val status = (e.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            return listOfNotNull(e.errorCodeName, status?.let { "HTTP $it" }).joinToString(" · ")
        }
    }
}
