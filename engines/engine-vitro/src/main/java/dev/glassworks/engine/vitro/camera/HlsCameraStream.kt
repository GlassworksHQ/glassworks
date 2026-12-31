/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.camera

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Handler
import android.os.SystemClock
import android.view.TextureView
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import dev.glassworks.OpenDecoders
import dev.glassworks.freeDecoders
import dev.glassworks.releaseThen
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

/**
 * HA's HLS stream (the `stream` integration) as a [CameraStream], the way `ha-hls-player` plays it, on Media3's
 * ExoPlayer instead of hls.js:
 *
 * - The address comes from `camera/stream` over the dashboard's WebSocket, as the frontend's `fetchStreamUrl` asks
 *   for it, made absolute on HA's origin. Its path carries HA's stream token, so the playlist and segments need no
 *   other credentials (the frontend's `fetch` and hls.js send none either).
 * - hls.js's settings, where ExoPlayer has them: 30 s manifest, playlist and fragment timeouts (the connection's
 *   connect and read timeouts), and catching up with the live edge at up to 2× (`maxLiveSyncPlaybackRate`). LL-HLS
 *   is played whenever HA offers it: hls.js turns `lowLatencyMode` off past two streams because a browser keeps at
 *   most six HTTP/1.1 connections per host, a limit a panel's own HTTP stack doesn't have. `backBufferLength` caps
 *   what hls.js keeps behind the playhead; ExoPlayer keeps none, which is less on a panel.
 * - It starts playing once [BUFFER_FOR_PLAYBACK_MS] of media is in, as hls.js lets the `<video>` play with its first
 *   fragment, not after ExoPlayer's default 2.5 s ([loadControl]). Where it starts is the live edge less the
 *   playlist's hold-back (LL-HLS's `PART-HOLD-BACK`, else three target durations), as hls.js's `liveSyncDurationCount`
 *   and its low-latency mode put it.
 * - Muted, as HA's cards are, and with the audio track off, so no audio decoder runs and no output is open. Only a
 *   two-way camera's More Info turns it on ([sound]).
 * - The picture draws in a [TextureView] on every Android version, not a SurfaceView: a panel whose screen is rotated
 *   (the S1's) has a composer that overlays only one video, so a surface per camera pushed the whole window onto the
 *   GPU at video rate and scrolling slowed down. It stays clear (alpha 0) until the first frame, so the card's still
 *   shows while the stream connects.
 * - Off screen ([setRendering] false), once its first frame is in, the player lets go of the view: it keeps
 *   decoding (Media3 renders to a placeholder surface), so it's live again at once, but draws nothing.
 * - Fallen behind the live window, it goes back to the live edge, as hls.js does; any other playback error, and
 *   `camera/stream` failing, is the stream failing (HA's `hasVideo: false`).
 * - No first frame within [NO_VIDEO_MS] of getting the address (a playlist polled that never brings a segment in) is
 *   the stream failing too, as WebRTC's player gives up without video. This wait is Vitro's own: HA's `ha-hls-player`
 *   (frontend 20261125.1) has no first-frame timeout and waits for good. Here the camera's choice moves on and tries video
 *   again later, rather than keep a player that plays nothing. The wait counts from the moment its view has a surface
 *   (a view not drawn yet could show no frame), so a surface that comes late still gets the whole wait.
 *
 * Paused ([setActive] false), the player is released: decoders, buffers and connections go. Resumed, it asks
 * `camera/stream` again (HA keeps the same stream while it's alive, and starts a new one if it ended).
 */
@OptIn(markerClass = [UnstableApi::class])
class HlsCameraStream internal constructor(
    context: Context,
    private val main: Handler,
    private val entityId: String,
    private val haBase: String,
    private val callWs: (msg: JSONObject, done: (success: Boolean, result: Any?, error: JSONObject?) -> Unit) -> Unit,
    private val newPlayer: (Context) -> ExoPlayer,
    private val newSource: (url: String) -> MediaSource,
    /** Where the player draws: the [view] (tests give the player a surface of their own). */
    private val attachOutput: (ExoPlayer, TextureView) -> Unit,
    /** The player lets go of the [view] (off screen). */
    private val detachOutput: (ExoPlayer, TextureView) -> Unit = { p, _ -> p.clearVideoSurface() },
    /** Whether the [view] has a surface a frame can be drawn on (tests say yes). */
    private val hasSurface: (TextureView) -> Boolean = { it.isAvailable },
) : CameraStream, CameraStreamVideoSize {
    constructor(host: CameraStreamHost, entityId: String) : this(
        host.context, host.main, entityId, host.haBase, host.callWs, ::defaultPlayer, ::defaultSource,
        attachOutput = { p, v -> p.setVideoTextureView(v) },
    )

    private val appContext = context
    private val output: TextureView = object : TextureView(context) {
        private var exoListener: SurfaceTextureListener? = null
        private val bridge = object : SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                exoListener?.onSurfaceTextureAvailable(surface, width, height)
                if (!closed) listener?.onSurfaceReady()
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                exoListener?.onSurfaceTextureSizeChanged(surface, width, height)
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                if (!closed) listener?.onSurfaceLost()
                return exoListener?.onSurfaceTextureDestroyed(surface) ?: true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                exoListener?.onSurfaceTextureUpdated(surface)
            }
        }

        init {
            alpha = 0f
            super.setSurfaceTextureListener(bridge)
        }

        override fun setSurfaceTextureListener(listener: SurfaceTextureListener?) {
            exoListener = listener
            super.setSurfaceTextureListener(bridge)
        }

        override fun getSurfaceTextureListener(): SurfaceTextureListener? = exoListener
    }
    override val view: View get() = output
    override val surfaceReady: Boolean get() = hasSurface(output)

    /** The frames the player handed the surface since [frameReport] last ran (its playback thread counts them). */
    private val framesPending = AtomicInteger(0)

    /** The [generation] those frames came in (the playback thread's last write). */
    @Volatile
    private var framesGen = -1

    /**
     * Each frame's report, on the main thread: one Runnable for the stream's life, posted once for however many frames
     * came meanwhile, so a frame allocates nothing and the main thread hears of each one.
     */
    private val frameReport = Runnable {
        val n = framesPending.getAndSet(0)
        if (closed || framesGen != generation || !firstFrameSeen || !outputAttached) return@Runnable
        repeat(n) { listener?.onFrameRendered() }
    }

    /** On screen ([setRendering]). */
    private var rendering = true

    /** The player draws into [output] now. */
    private var outputAttached = false

    /** Read on the player's playback thread too: whether it wants each frame ([CameraStream.Listener.wantsFrames]). */
    @Volatile
    override var listener: CameraStream.Listener? = null

    private val audio = object : CameraSound {
        override var hasSound = false
            set(value) {
                if (field == value) return
                field = value
                onSound?.invoke()
            }
        override var muted = true
            set(value) {
                if (field == value) return
                field = value
                player?.let(::applySound)
            }
        override var onSound: (() -> Unit)? = null
    }
    override val sound: CameraSound get() = audio

    private fun applySound(p: ExoPlayer) {
        p.volume = if (audio.muted) 0f else 1f
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, audio.muted).build()
    }

    override var videoWidth = 0
        private set
    override var videoHeight = 0
        private set

    private var started = false
    private var closed = false
    private var active = true
    private var player: ExoPlayer? = null
    /** From a player's start until its decoders are free ([OpenDecoders]). */
    private var decoder: AutoCloseable? = null

    /** Bumped by each connect and disconnect: a `camera/stream` answer or player event of an earlier one is dropped. */
    private var generation = 0
    private var startedAt = 0L
    private var firstFrameSeen = false

    /** The [NO_VIDEO_MS] wait's token on [main]: removed with the first frame and each disconnect. */
    private val noVideoToken = Any()

    /** When the [NO_VIDEO_MS] wait's surface was first seen ([SystemClock.uptimeMillis]), or -1 while it has none. */
    private var surfaceAt = -1L

    /**
     * The wait counts from the moment a frame could be drawn: without a surface it looks again every [SURFACE_POLL_MS],
     * and a surface first seen now gets the whole [NO_VIDEO_MS].
     */
    private val noVideo: Runnable = Runnable {
        if (closed || player == null || firstFrameSeen) return@Runnable
        val now = SystemClock.uptimeMillis()
        when {
            !hasSurface(output) -> surfaceAt = -1L
            surfaceAt < 0 -> surfaceAt = now
            now - surfaceAt >= NO_VIDEO_MS -> return@Runnable fail("hls: no_video")
        }
        postNoVideo(if (surfaceAt < 0) now + SURFACE_POLL_MS else surfaceAt + NO_VIDEO_MS)
    }

    private fun postNoVideo(at: Long) {
        main.postAtTime(noVideo, noVideoToken, at)
    }

    /** The [NO_VIDEO_MS] wait runs (tests). */
    internal val noVideoPending: Boolean get() = main.hasMessages(0, noVideoToken)

    private fun armNoVideo() {
        main.removeCallbacksAndMessages(noVideoToken)
        val now = SystemClock.uptimeMillis()
        surfaceAt = if (hasSurface(output)) now else -1L
        postNoVideo(if (surfaceAt < 0) now + SURFACE_POLL_MS else now + NO_VIDEO_MS)
    }

    /** The playlist address `camera/stream` gave last (tests, logs). */
    var url: String? = null
        private set

    override fun start() {
        if (started || closed) return
        started = true
        if (active) connect()
    }

    override fun setActive(active: Boolean) {
        if (closed || this.active == active) return
        this.active = active
        if (!started) return
        if (active) connect() else disconnect()
    }

    override fun setRendering(rendering: Boolean) {
        if (closed || this.rendering == rendering) return
        this.rendering = rendering
        applyOutput()
    }

    /** The player draws into the view while on screen, and until its first frame in any case (it says the stream plays). */
    private fun applyOutput() {
        val p = player ?: return
        val want = rendering || !firstFrameSeen
        if (want == outputAttached) return
        outputAttached = want
        if (want) attachOutput(p, output) else detachOutput(p, output)
    }

    override fun close() {
        if (closed) return
        closed = true
        listener = null
        audio.onSound = null
        disconnect()
    }

    private fun connect() {
        disconnect()
        val gen = generation
        startedAt = SystemClock.elapsedRealtime()
        firstFrameSeen = false
        // Clear again until this start's (or resume's) first frame: the last frame of before never shows as live.
        output.alpha = 0f
        callWs(JSONObject().put("type", "camera/stream").put("entity_id", entityId)) { ok, result, error ->
            main.post {
                if (closed || gen != generation) return@post
                val path = (result as? JSONObject)?.optString("url").orEmpty()
                if (!ok || path.isEmpty()) {
                    fail("camera/stream: ${error?.optString("code")?.ifEmpty { null } ?: "no stream"}")
                    return@post
                }
                play(gen, absolute(haBase, path))
            }
        }
    }

    private fun play(gen: Int, playlist: String) {
        url = playlist
        val p = newPlayer(appContext)
        player = p
        decoder = OpenDecoders.opened("hls_camera") { done -> p.freeDecoders(done) }
        applySound(p)
        p.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (closed || gen != generation) return
                output.alpha = 1f
                if (!firstFrameSeen) {
                    firstFrameSeen = true
                    main.removeCallbacksAndMessages(noVideoToken)
                    listener?.onFirstFrame(SystemClock.elapsedRealtime() - startedAt)
                    // Off screen since before its first frame: it lets go of the view now that it has shown one.
                    applyOutput()
                }
            }

            /** Its tracks, played or not: `_reportStreams`, which reads them off the playlist's codecs. */
            override fun onTracksChanged(tracks: Tracks) {
                if (closed || gen != generation || tracks.isEmpty) return
                audio.hasSound = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width <= 0 || videoSize.height <= 0) return
                val w = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt().coerceAtLeast(1)
                val h = videoSize.height
                if (w == videoWidth && h == videoHeight) return
                videoWidth = w
                videoHeight = h
                // After the first frame (which reads the size itself) the card may not hear of every frame: told here.
                if (!closed && gen == generation && firstFrameSeen) listener?.onVideoSize()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (closed || gen != generation) return
                if (playbackState == Player.STATE_ENDED) {
                    disconnect()
                    listener?.onEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (closed || gen != generation) return
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    // hls.js keeps a live stream at its edge on its own: back to the live edge.
                    p.seekToDefaultPosition()
                    p.prepare()
                    return
                }
                fail("hls: ${error.errorCodeName}")
            }
        })
        // Each frame the player hands the surface (on its playback thread): a rendered frame, after the first. Only
        // while someone wants to hear of each one (Clarity measuring, a card whose still isn't covered yet); then
        // counted, and one report posted for the frames since the last ran.
        p.setVideoFrameMetadataListener { _, _, _, _ ->
            if (listener?.wantsFrames == true) {
                framesGen = gen
                if (framesPending.getAndIncrement() == 0) main.post(frameReport)
            }
        }
        attachOutput(p, output)
        outputAttached = true
        p.setMediaSource(newSource(playlist))
        p.playWhenReady = true
        p.prepare()
        armNoVideo()
    }

    private fun fail(reason: String) {
        disconnect()
        listener?.onError(reason)
    }

    private fun disconnect() {
        generation++
        main.removeCallbacksAndMessages(noVideoToken)
        outputAttached = false
        val p = player ?: return
        player = null
        val open = decoder
        decoder = null
        runCatching { p.releaseThen { open?.close() } }
    }

    internal companion object {
        /** hls.js's manifest, playlist and fragment loading timeouts in HA's player. */
        const val TIMEOUT_MS = 30_000

        /** How long a stream has, from its address, to show its first frame: hls.js's fragment loading timeout. */
        const val NO_VIDEO_MS = TIMEOUT_MS.toLong()

        /** How often a stream waiting for video without a surface looks for one. */
        const val SURFACE_POLL_MS = 1_000L

        /** hls.js's `maxLiveSyncPlaybackRate` in HA's player. */
        const val MAX_LIVE_SYNC_SPEED = 2f

        /** Media buffered before playback starts: ExoPlayer's default is 2.5 s, which a live camera waits through. */
        const val BUFFER_FOR_PLAYBACK_MS = 500

        /** Before playback starts again after the buffer ran dry (ExoPlayer's default 5 s). */
        const val BUFFER_AFTER_REBUFFER_MS = 1_000

        /** The least and most media it keeps ahead (ExoPlayer's defaults 50 s each): a live camera has only seconds. */
        const val MIN_BUFFER_MS = 1_500
        const val MAX_BUFFER_MS = 4_000

        /** Short buffers for a live camera ([BUFFER_FOR_PLAYBACK_MS]), by time rather than by bytes. */
        fun loadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, BUFFER_FOR_PLAYBACK_MS, BUFFER_AFTER_REBUFFER_MS)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        fun defaultPlayer(context: Context): ExoPlayer = ExoPlayer.Builder(context).setLoadControl(loadControl()).build()

        fun defaultSource(url: String): MediaSource {
            val http = DefaultHttpDataSource.Factory()
                .setConnectTimeoutMs(TIMEOUT_MS)
                .setReadTimeoutMs(TIMEOUT_MS)
                // HA's stream never redirects across protocols: one that does (a proxy) isn't followed.
                .setAllowCrossProtocolRedirects(false)
            return HlsMediaSource.Factory(http)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem(url))
        }

        fun mediaItem(url: String): MediaItem = MediaItem.Builder()
            .setUri(url)
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .setLiveConfiguration(MediaItem.LiveConfiguration.Builder().setMaxPlaybackSpeed(MAX_LIVE_SYNC_SPEED).build())
            .build()

        /** HA's `hassUrl(path)`: the path `camera/stream` returns, on HA's origin (always, as the frontend does). */
        fun absolute(haBase: String, path: String): String = haBase.trimEnd('/') + "/" + path.trimStart('/')
    }
}
