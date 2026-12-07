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
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import dev.glassworks.audio.Loudness
import java.nio.ByteBuffer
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
    /** The request headers of the item playing (an FCast sender's), sent with every request for it. */
    private val headers = HashMap<String, String>()
    private var http: DefaultHttpDataSource.Factory? = null
    private var surface: SurfaceView? = null
    private var master = 1f
    private var stream = 1f
    private var ducked = false
    /** Live-window recoveries since the stream last played: a broken live manifest fails instead of looping. */
    private var recoveries = 0
    /** The item turned out live (no length once ready): it stays live while it buffers. */
    private var liveSeen = false

    override var listener: VideoEngine.Listener? = null

    /** How loud the item plays, for the audio halo's breathing: the player's 16-bit output feeds it. */
    val loudness = Loudness()

    private val events = object : Player.Listener {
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
            listener?.failed(words(error), detail(error))
        }
    }

    private fun player(): ExoPlayer = player ?: run {
        check(Looper.myLooper() == Looper.getMainLooper()) { "the video engine runs on the main thread" }
        val http = DefaultHttpDataSource.Factory().also { this.http = it }
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true) // a plain-http link that moved to https still plays
            .setConnectTimeoutMs(CONNECT_MS)
            .setReadTimeoutMs(READ_MS)
        ExoPlayer.Builder(app, meteredRenderers())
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
                surface?.let(p::setVideoSurfaceView)
                player = p
            }
    }

    /** The default renderers, with the audio output passing a copy of what it plays to [loudness]. */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun meteredRenderers() = object : DefaultRenderersFactory(app) {
        override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
            DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(TeeAudioProcessor(object : TeeAudioProcessor.AudioBufferSink {
                    private var pcm16 = false
                    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) { pcm16 = encoding == C.ENCODING_PCM_16BIT }
                    override fun handleBuffer(buffer: ByteBuffer) { if (pcm16) loudness.feed(buffer) }
                })))
                .build()
    }

    override fun load(url: String, startMs: Long, headers: Map<String, String>, mimeType: String?) {
        val p = player()
        this.headers.clear(); this.headers.putAll(headers)
        http?.setDefaultRequestProperties(headers)
        recoveries = 0
        liveSeen = false
        stream = 1f
        p.volume = volume()
        p.setPlaybackSpeed(1f)
        // No start: the media's own default position, which for a live stream is its live edge (0 would be its oldest part).
        // A sender's HLS link may not end in .m3u8: its MIME type says what it is.
        val item = MediaItem.Builder().setUri(url).apply { mediaMime(mimeType)?.let(::setMimeType) }.build()
        // A type no module here plays (DASH, RTSP) throws while the source is made: report it, never crash the looper.
        try {
            if (startMs > 0) p.setMediaItem(item, startMs) else p.setMediaItem(item)
        } catch (e: RuntimeException) {
            listener?.failed(UNSUPPORTED, e.javaClass.simpleName)
            return
        }
        p.playWhenReady = true
        p.prepare()
    }

    override fun play() { player?.let { if (it.playbackState == Player.STATE_IDLE) it.prepare(); it.play() } }
    override fun pause() { player?.pause() }
    override fun seekTo(ms: Long) { player?.seekTo(ms) }
    override fun setSpeed(speed: Float) { player?.setPlaybackSpeed(speed) }

    override fun setMasterGain(gain: Float) { master = gain.coerceIn(0f, 1f); player?.volume = volume() }
    override fun setStreamGain(gain: Float) { stream = gain.coerceIn(0f, 1f); player?.volume = volume() }
    override fun setDucked(ducked: Boolean) { this.ducked = ducked; player?.volume = volume() }

    private fun volume() = master * stream * if (ducked) DUCKED else 1f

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
        const val UNSUPPORTED = "This panel plays video and audio files and HLS streams, not this kind of link yet."
        /** The level the picture's sound drops to while voice, an announcement or a sound holds the speaker. */
        const val DUCKED = 0.15f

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
