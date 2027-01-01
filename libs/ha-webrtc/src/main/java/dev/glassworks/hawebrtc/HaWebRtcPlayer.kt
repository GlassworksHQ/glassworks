package dev.glassworks.hawebrtc

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.View
import androidx.annotation.MainThread

/**
 * Plays a Home Assistant camera over WebRTC in a [view], as HA's frontend does: [HaWebRtcStream] on libwebrtc, with
 * hardware H.264 decoding where the device has it, drawn into a TextureView.
 *
 * Main thread only, and every [Listener] call comes on the main thread. The view is transparent until the first
 * frame. Each player runs its connection on a thread of its own; libwebrtc's factory and EGL context are shared by
 * players with the same playout policy and freed 30 s after the last one closes, so a player opened again
 * soon (a view rebuilt, a dialog opened) doesn't make them again. [prewarm] makes them ahead of a player.
 *
 * - [start] connects and plays (once).
 * - [setActive] false stops drawing, and closes the connection after [HaWebRtcStream.Options.idleTeardownMs];
 *   true resumes.
 * - [setRendering] false keeps playing but stops drawing (the view is off screen); true draws again at once.
 * - [close] frees everything: the connection, HA's session, the decoder, the render thread and the player's thread.
 *   No listener call comes after it.
 */
public class HaWebRtcPlayer internal constructor(
    context: Context,
    private val channel: HaCommandChannel,
    /** The camera entity (`camera.front_door`). */
    public val entityId: String,
    private val options: Options,
    /** Lends this player all it has of libwebrtc. It never uses another pool's. */
    internal val pool: PlayerPool,
    private val video: VideoOutput,
) {
    @JvmOverloads
    public constructor(
        context: Context,
        channel: HaCommandChannel,
        entityId: String,
        options: Options = Options(),
    ) : this(context, channel, entityId, options, options.pool, videoOutput(context, options))

    /** How the player behaves. */
    public class Options public constructor(
        /** The connection's behaviour: audio, timeout, reconnecting, pausing. */
        public val stream: HaWebRtcStream.Options,
        /** How the picture fills [view]. */
        public val scaling: VideoScaling,
        /** The view the picture draws into. */
        public val view: VideoViewKind,
        /**
         * True adds at least 250 ms of delay, so several cameras at once pause less. Only for video nobody answers:
         * never for a doorbell, an intercom, a call or a camera that can talk. Refused together with
         * [HaWebRtcStream.Options.audio].
         */
        passiveCamera: Boolean,
    ) {
        @JvmOverloads
        public constructor(
            stream: HaWebRtcStream.Options = HaWebRtcStream.Options(),
            scaling: VideoScaling = VideoScaling.FIT,
            view: VideoViewKind = VideoViewKind.TEXTURE_VIEW,
        ) : this(stream, scaling, view, passiveCamera = false)

        init {
            require(!passiveCamera || !stream.audio) { "Passive cameras cannot use audio" }
        }

        internal val pool = if (passiveCamera) WebRtcRuntime.passive else WebRtcRuntime.standard

        /** Prepare only this player's factory before starting it. */
        public fun prewarm(context: Context) { pool.prewarm(context.applicationContext ?: context) }

        /** Like [HaWebRtcPlayer.whenPreparing], scoped to this player's factory. */
        @MainThread
        public fun whenPreparing(ready: Runnable): StreamScheduler.Cancellable? = watch(pool, ready)
    }

    /** What the player reports, on the main thread. */
    public interface Listener {
        /** The first frame since [start] or the last resume is on screen, [sinceStartMs] after it. */
        public fun onFirstFrame(sinceStartMs: Long, width: Int, height: Int)

        /** Each frame drawn after the first. */
        public fun onFrameRendered() {}

        /** The connection failed and the player is reconnecting (connection [attempt] of a row). */
        public fun onReconnecting(attempt: Int, error: HaError) {}

        /** The camera can't play, or stopped and couldn't come back ([HaWebRtcStream]'s codes). Last call. */
        public fun onError(error: HaError)
    }

    /**
     * Optional for a [Listener]: whether it wants [Listener.onFrameRendered] for each frame now. While [wantsFrames] is
     * false, the player skips the report of a frame that changes nothing (same run, same size), and the main-thread
     * task that would bring it; the first frame, a new size and errors are still reported. A listener that doesn't
     * implement it hears of every frame. Its own interface, not a member of [Listener], so a listener compiled before
     * it existed keeps working. Read on the main thread.
     */
    public interface FrameDemand {
        /** True while the listener wants a report of every rendered frame; false lets the player skip unchanged ones. */
        public val wantsFrames: Boolean
    }

    private val appContext: Context = context.applicationContext ?: context
    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private var preparation: StreamScheduler.Cancellable? = null
    private var started = false
    private var closed = false
    private var active = true

    // The player's thread only.
    private var runtime: PlayerParts? = null
    private var stream: HaWebRtcStream? = null
    private var peer: PlayerPeer? = null
    private var silent = false

    private fun applyMuted(muted: Boolean) {
        silent = muted
        peer?.setMuted(muted)
    }

    private fun heardFrom(sound: Boolean) {
        main.post {
            if (closed || hasSound == sound) return@post
            hasSound = sound
            onSound?.invoke(sound)
        }
    }

    /** Where the report goes. Main thread. */
    public var listener: Listener? = null

    /**
     * Called on the main thread when the view gets a surface to draw on (true) or loses it (false): a frame can be on
     * screen only while it has one. A property rather than a [Listener] member, so listeners compiled against an
     * earlier release keep working. Main thread.
     */
    public var onSurface: ((ready: Boolean) -> Unit)? = null

    /**
     * Silences the camera's sound, or plays it again, at once and on the connection there is. It holds for the connections
     * after it too. While every player is muted or has no sound, no audio output is open. Only for a player that plays
     * sound ([HaWebRtcStream.Options.audio]); any other is silent whatever this says. Main thread.
     */
    public var muted: Boolean = false
        @MainThread
        set(value) {
            if (field == value) return
            field = value
            worker?.post { applyMuted(value) }
        }

    /** Whether the camera sends sound, as it last answered. False for a player that doesn't play any. Main thread. */
    public var hasSound: Boolean = false
        private set

    /** Called on the main thread when [hasSound] changes. Main thread. */
    public var onSound: ((hasSound: Boolean) -> Unit)? = null

    /** Return audio changes, including a camera refusing the offer. Main thread. */
    public var onMicrophone: ((MicrophoneState) -> Unit)? = null

    /** Loudness from 0 to 1 in steps of 0.05 while sending audio. Main thread. */
    public var onMicrophoneLevel: ((Float) -> Unit)? = null

    /** Permission was denied for this player. Open a new player after granting it, as in HA. */
    public var microphoneDenied: Boolean = false
        private set

    /**
     * Send microphone audio to this camera. Call only from an explicit user action after granting RECORD_AUDIO,
     * with [HaWebRtcStream.Options.audio] enabled after [start]. False cancels a pending request as well.
     * Pausing stops recording immediately. Resuming never enables it. Watch [onMicrophone] for the result.
     */
    @MainThread
    public fun setMicrophoneEnabled(enabled: Boolean) {
        if (closed) return
        if (enabled) {
            if (active && started && options.stream.audio && !microphoneDenied) {
                microphoneDenied = appContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED
            }
            if (!active || !started || !options.stream.audio || microphoneDenied) {
                onMicrophone?.invoke(MicrophoneState.FAILED)
                return
            }
        }
        worker?.post { stream?.setMicrophoneEnabled(enabled) }
    }

    /** Queue a stop and notify the main thread once the worker has detached the recorder.
     * The acknowledgement survives an immediate [close]. If the worker has quit, [stopped] runs inline. */
    @MainThread
    public fun stopMicrophone(stopped: () -> Unit) {
        val w = worker ?: return stopped()
        val queued = w.post {
            stream?.setMicrophoneEnabled(false)
            main.post(stopped)
        }
        if (!queued) stopped()
    }

    init {
        video.onSurface = { ready -> if (!closed) onSurface?.invoke(ready) }
    }

    /**
     * The picture's width in pixels as shown (rotation applied), 0 until the first frame. Main thread; it is up to date
     * when [Listener.onFirstFrame] and [Listener.onFrameRendered] are called.
     */
    public var videoWidth: Int = 0
        private set

    /** The picture's height in pixels, as [videoWidth]. */
    public var videoHeight: Int = 0
        private set

    /**
     * The view has a surface to draw on: a frame can be on screen from now on. The view gets one once it is laid
     * out in a window; [onSurface] says when. Main thread.
     */
    public val surfaceReady: Boolean get() = video.surfaceReady

    /** The picture. Place it before [start]; it stays usable until [close]. */
    public val view: View get() = video.view

    /** How the picture fills [view]. Main thread. */
    public var scaling: VideoScaling
        get() = video.scaling
        set(value) {
            video.scaling = value
        }

    /** Connects and plays. Once: a second call, or one after [close], does nothing. */
    @MainThread
    public fun start() {
        if (started || closed) return
        started = true
        val t = HandlerThread("ha-webrtc").apply { start() }
        val w = Handler(t.looper)
        thread = t
        worker = w
        val startActive = active
        val startMuted = muted
        w.post {
            silent = startMuted
            WebRtcRuntime.rendererUnavailable?.let { why ->
                return@post report { it.onError(HaError(HaWebRtcStream.START_FAILED, "renderer: $why")) }
            }
            // Ask HA immediately. Setup runs in parallel, so a blocked Android audio service
            // cannot hold this queue, its timeout, a microphone stop or teardown.
            val scheduler = HandlerScheduler(w)
            fun make(config: WebRtcClientConfig, audio: Boolean, events: WebRtcPeer.Events, sendAudio: Boolean): PlayerPeer =
                checkNotNull(runtime) { "libwebrtc isn't ready" }
                    .peer(PeerSeat(video, scheduler, silent, ::heardFrom), config, audio, events, sendAudio).also { peer = it }
            val s = HaWebRtcStream(channel, entityId, { config, audio, events -> make(config, audio, events, false) }, scheduler, options.stream)
            if (options.stream.audio) s.microphonePeers = WebRtcPeer.Factory { config, audio, events -> make(config, audio, events, true) }
            s.onMicrophone = { state ->
                main.post { if (!closed) onMicrophone?.invoke(state) }
            }
            s.onLevel = { level ->
                main.post { if (!closed && active) onMicrophoneLevel?.invoke(level) }
            }
            s.listener = Events()
            s.steadyFrames = steady
            stream = s
            s.setActive(startActive)
            s.preparing = true
            s.start()
        }
        preparation = pool.prepare(appContext) { result ->
            if (!w.post { prepared(result) }) result.onSuccess { pool.release() }
        }
    }

    private fun prepared(result: Result<PlayerParts>) {
        val s = stream
        if (s == null || s.ended) {
            result.onSuccess { pool.release() }
            return
        }
        val rt = result.getOrElse {
            return failStart(s, "libwebrtc: ${it.message}")
        }
        // The render thread's EGL context can fail too (no EGL config, a lost display): give the runtime back and
        // report it, as for the runtime itself, so the caller closes the player. The check, the start and the
        // record of a failure are one step across every player, so after one failure no other player tries.
        val rendererFailed = synchronized(WebRtcRuntime.rendererLock) {
            WebRtcRuntime.rendererUnavailable ?: try {
                video.init(rt.egl)
                null
            } catch (e: RuntimeException) {
                (e.message ?: e.javaClass.simpleName).also { WebRtcRuntime.rendererUnavailable = it }
            }
        }
        if (rendererFailed != null) {
            pool.release()
            return failStart(s, "renderer: $rendererFailed")
        }
        runtime = rt
        s.preparing = false
    }

    /**
     * The player's start failed after its stream started ([start]): the stream closes (its request to HA, if out,
     * lands on nothing) and the failure is reported, as before the stream existed. The player's thread.
     */
    private fun failStart(s: HaWebRtcStream, why: String) {
        try {
            s.close()
        } finally {
            if (stream === s) stream = null
            report { it.onError(HaError(HaWebRtcStream.START_FAILED, why)) }
        }
    }

    /** False pauses (nothing drawn; the connection closes after a while), true resumes. Main thread. */
    @MainThread
    public fun setActive(active: Boolean) {
        if (closed || this.active == active) return
        this.active = active
        // A frame report the player's thread posts before it applies this belongs to the run that just ended: the
        // new run reaches that thread with the change itself.
        val run = ++viewRun
        val w = worker
        if (w == null) workerRun = run else w.post {
            workerRun = run
            stream?.setActive(active)
        }
    }

    /**
     * False: the stream plays on (its connection and decoder stay, so it shows again at once) but its frames aren't
     * drawn, as for a view off screen; the first frame is drawn anyway, as it's [Listener.onFirstFrame]. True draws
     * again. Main thread.
     */
    @MainThread
    public fun setRendering(rendering: Boolean) {
        if (closed) return
        video.rendering = rendering
    }

    /**
     * The [HaCommandChannel]'s connection to Home Assistant is back after a drop: a player waiting to reconnect tries
     * now ([HaWebRtcStream.connectionRestored]). Main thread.
     */
    @MainThread
    public fun connectionRestored() {
        if (closed) return
        worker?.post { stream?.connectionRestored() }
    }

    /** Ends playback and frees everything. Idempotent. Main thread. */
    @MainThread
    public fun close(): Unit = end(null)

    /**
     * [close], and [done] runs once the connection and its decoders are really free, which is a moment after this
     * returns: for an app that is about to end its process. Once for each call, also when the player is closed already
     * or never started, on any thread, this one included. It also runs when nothing more can be freed, because the
     * player's own thread has ended. Main thread.
     */
    @MainThread
    public fun close(done: Runnable): Unit = end(done)

    private fun end(done: Runnable?) {
        val w = worker
        if (closed) {
            // Behind a teardown that still runs; at once after it, when the thread takes nothing any more.
            if (done != null && (w == null || !w.post(done))) done.run()
            return
        }
        closed = true
        preparation?.cancel()
        preparation = null
        listener = null
        onMicrophone = null
        onMicrophoneLevel = null
        onSound = null
        if (w == null) {
            done?.run()
            return
        }
        val t = thread
        val queued = w.post {
            // Every step runs, whatever an earlier one throws (a channel's unsubscribe, say).
            try {
                stream?.close()
            } finally {
                stream = null
                peer = null
                try {
                    video.release()
                } finally {
                    try {
                        if (runtime != null) pool.release()
                    } finally {
                        runtime = null
                        t?.quitSafely()
                        // Until teardown finishes, a stop must still queue behind it.
                        main.post { worker = null }
                        done?.run()
                    }
                }
            }
        }
        if (!queued) {
            worker = null
            done?.run()
        }
    }

    /** What every player shares: libwebrtc's parts, made ahead of one with [prewarm]. */
    public companion object {
        private fun videoOutput(context: Context, options: Options): VideoOutput = when (options.view.resolved()) {
            VideoViewKind.SURFACE_VIEW -> VideoSurfaceView(context, options.scaling)
            else -> VideoTextureView(context, options.scaling)
        }

        /**
         * Makes libwebrtc's shared parts (its factory and EGL context) off the main thread, ahead of a player that is
         * about to start: they stay 30 s for one to take them. Any thread; a failure is left
         * for the player to report.
         */
        @JvmStatic
        public fun prewarm(context: Context) {
            val app = context.applicationContext ?: context
            WebRtcRuntime.standard.prewarm(app)
        }

        /**
         * While shared setup is pending, notify [ready] on the main thread when it finishes,
         * even if this player is closed to make room for another stream. Null if already idle.
         */
        @MainThread
        public fun whenPreparing(ready: Runnable): StreamScheduler.Cancellable? = watch(WebRtcRuntime.standard, ready)

        private fun watch(pool: WebRtcRuntime.Pool, ready: Runnable): StreamScheduler.Cancellable? {
            val main = Handler(Looper.getMainLooper())
            var cancelled = false
            val waiting = pool.whenPreparing { main.post { if (!cancelled) ready.run() } } ?: return null
            return StreamScheduler.Cancellable {
                cancelled = true
                waiting.cancel()
            }
        }
    }

    private fun report(call: (Listener) -> Unit) {
        main.post { if (!closed) listener?.let(call) }
    }

    /** Like [report], with the picture's size updated first. */
    private fun frame(width: Int, height: Int, call: (Listener) -> Unit) {
        val run = workerRun
        main.post {
            // A report from before a pause or resume (still queued here when it happened) is dropped, size and all.
            if (closed || run != viewRun) return@post
            videoWidth = width
            videoHeight = height
            deliveredRun = run
            listener?.let(call)
        }
    }

    /** The [viewRun] of the last frame report delivered, the size it set ([videoWidth]) included. Main thread. */
    private var deliveredRun = -1

    /** Frames [steady] took since [steadyReport] last ran. Main thread. */
    private var steadyPending = 0

    /**
     * Each steady frame's [Listener.onFrameRendered]: one Runnable for the player's life, posted once for the frames
     * that came before it ran. Posted, not called, as a TextureView reports its frame from inside its own draw.
     */
    private val steadyReport = Runnable {
        val n = steadyPending
        steadyPending = 0
        if (closed || deliveredRun != viewRun) return@Runnable
        repeat(n) { listener?.onFrameRendered() }
    }

    /**
     * A frame of a run that plays on (the stream says so), drawn on the main thread: when the main thread already had
     * this run's report at this size, it's reported from here, with nothing allocated and no hop to the player's
     * thread and back. Anything else (a new size, a pause or resume since) goes the usual way, through [frame].
     */
    internal val steady = HaWebRtcStream.SteadyFrames { width, height ->
        if (closed || Looper.myLooper() !== main.looper || deliveredRun != viewRun || width != videoWidth || height != videoHeight) {
            false
        } else {
            // Nobody listens for each frame ([FrameDemand]): the frame is drawn, and taken, with nothing posted.
            if ((listener as? FrameDemand)?.wantsFrames != false && steadyPending++ == 0) main.post(steadyReport)
            true
        }
    }

    /**
     * The viewing run on the main thread: bumped by each pause and resume. A frame report carries the run it was
     * posted in (read on the player's thread), so one still queued from the run before isn't delivered.
     */
    @Volatile
    private var viewRun = 0

    /** [viewRun] as the player's thread has applied it: frame reports are stamped with this. Its thread only. */
    private var workerRun = 0

    internal inner class Events : HaWebRtcStream.Listener {
        override fun onFirstFrame(sinceStartMs: Long, width: Int, height: Int) = frame(width, height) { it.onFirstFrame(sinceStartMs, width, height) }
        override fun onFrame(width: Int, height: Int) = frame(width, height) { it.onFrameRendered() }
        override fun onReconnecting(attempt: Int, error: HaError) = report { it.onReconnecting(attempt, error) }
        override fun onError(error: HaError) = report { it.onError(error) }
    }

    internal class HandlerScheduler(private val handler: Handler) : StreamScheduler {
        override fun post(task: Runnable) {
            handler.post(task)
        }

        override fun postDelayed(delayMs: Long, task: Runnable): StreamScheduler.Cancellable {
            val r = Runnable { task.run() }
            handler.postDelayed(r, delayMs)
            return StreamScheduler.Cancellable { handler.removeCallbacks(r) }
        }

        override fun nowMs(): Long = SystemClock.elapsedRealtime()
    }
}
