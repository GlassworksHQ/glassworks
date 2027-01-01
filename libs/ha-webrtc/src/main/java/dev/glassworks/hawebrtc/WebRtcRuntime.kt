package dev.glassworks.hawebrtc

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import livekit.org.webrtc.DefaultVideoDecoderFactory
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.PeerConnectionFactory
import livekit.org.webrtc.SoftwareVideoEncoderFactory
import livekit.org.webrtc.audio.JavaAudioDeviceModule
import livekit.org.webrtc.audio.cameraAudioModule
import java.util.concurrent.atomic.AtomicReference

/** What the player brings to each of its peers. */
internal class PeerSeat(val video: VideoOutput, val scheduler: StreamScheduler, val muted: Boolean, val onSound: (Boolean) -> Unit)

/** What a [PlayerPool] lends a player: the decoders' EGL context, and peers on the pool's own factory and sound switch. */
internal interface PlayerParts {
    val egl: EglBase.Context
    fun peer(seat: PeerSeat, config: WebRtcClientConfig, audio: Boolean, events: WebRtcPeer.Events, sendAudio: Boolean): PlayerPeer
}

/** Where a player gets its [PlayerParts]. Each successful [prepare] is given back with one [release]. */
internal interface PlayerPool {
    fun prepare(context: Context, done: (Result<PlayerParts>) -> Unit): StreamScheduler.Cancellable
    fun release()
}

/**
 * libwebrtc initializes once per process. Each pool owns its factory, audio module, playout switch and EGL
 * context. A silent camera cannot turn an intercom's speaker off, or inherit its microphone or timing.
 * Each pool stays [LINGER_MS] after its last player closes.
 *
 * Decoding is [DefaultVideoDecoderFactory]: the device's hardware decoders through MediaCodec first (H.264, what
 * cameras send, and VP8/VP9 where the chip has them), then libwebrtc's own software VP8, VP9 and AV1, then the
 * platform's software H.264. No video is sent, so the encoder factory is software-only and never used.
 */
internal object WebRtcRuntime {
    class Handle(val factory: PeerConnectionFactory, override val egl: EglBase.Context, val playout: Playout) : PlayerParts {
        override fun peer(seat: PeerSeat, config: WebRtcClientConfig, audio: Boolean, events: WebRtcPeer.Events, sendAudio: Boolean): PlayerPeer =
            LibWebRtcPeer(factory, config, audio, seat.video, events, seat.scheduler, playout, sendAudio, seat.muted, seat.onSound)
    }

    /** How long the parts stay after the last player gave them back. */
    const val LINGER_MS = 30_000L

    /**
     * Why a renderer couldn't start its EGL context in this process, once one couldn't (null until then). libwebrtc
     * M150's `EglThread.create()` starts its thread before it makes the context and leaves the thread running when that
     * fails, out of reach. So after one failure the players don't try again, and at most one thread is left behind.
     */
    @Volatile
    var rendererUnavailable: String? = null

    /** Held by a player while it checks [rendererUnavailable], starts its renderer and records a failure. */
    val rendererLock = Any()

    private class Parts(val factory: PeerConnectionFactory, val audio: JavaAudioDeviceModule, val egl: EglBase)

    private var initialized = false
    @SuppressLint("StaticFieldLeak")
    private var app: Context? = null

    val standard = Pool(null)
    // M150 has no Android per-receiver setter. Keep the adaptive upper bound and scope the floor to this factory.
    val passive = Pool("WebRTC-ForcePlayoutDelay/min_ms:250,max_ms:40950/")

    @Synchronized
    private fun initialize(context: Context) {
        if (initialized) return
        val appContext = context.applicationContext ?: context
        PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions.builder(appContext).createInitializationOptions())
        app = appContext
        initialized = true
    }

    class Pool(val trials: String?) : PlayerPool {
        val playout = Playout()
        private val parts = Lingering(LINGER_MS, { make(trials) }, ::dispose, Lingering.thread("ha-webrtc-linger"))
        private val setup = SharedPreparation<Handle>(SharedPreparation.worker("ha-webrtc-warm")) { release() }

        fun acquire(context: Context): Handle {
            initialize(context)
            val p = parts.acquire()
            return Handle(p.factory, p.egl.eglBaseContext, playout)
        }

        override fun release() = parts.release()

        // The warm reference stays live until each waiter has taken its own, even across a quick close and reopen.
        override fun prepare(context: Context, done: (Result<PlayerParts>) -> Unit): StreamScheduler.Cancellable =
            setup.start({ acquire(context) }) { result -> done(result.map { acquire(context) }) }

        fun prewarm(context: Context) {
            if (!parts.alive) setup.start({ acquire(context) })
        }

        fun whenPreparing(done: () -> Unit): StreamScheduler.Cancellable? =
            if (parts.alive) null else setup.watch { done() }
    }

    private fun make(trials: String?): Parts {
        val appContext = requireNotNull(app)
        // Kept local until all of it is made: a failure part-way (an exception, or a LinkageError from the native
        // library) releases what was made, and nothing is kept.
        val eglBase = EglBase.create()
        var adm: JavaAudioDeviceModule? = null
        try {
            adm = cameraAudio(appContext)
            val made = PeerConnectionFactory.builder()
                .apply { if (trials != null) setFieldTrials(trials) }
                .setAudioDeviceModule(adm)
                .setVideoDecoderFactory(CachedVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext)))
                .setVideoEncoderFactory(SoftwareVideoEncoderFactory())
                .createPeerConnectionFactory()
            return Parts(made, adm, eglBase)
        } catch (e: Throwable) {
            adm?.let { runCatching { it.release() } }
            runCatching { eglBase.release() }
            throw e
        }
    }

    internal fun cameraAudio(appContext: Context): JavaAudioDeviceModule {
        // A camera's sound plays as media. Only an explicit talk request attaches an audio sender.
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
        val samples = JavaAudioDeviceModule.SamplesReadyCallback {
            if (it.audioFormat == android.media.AudioFormat.ENCODING_PCM_16BIT) {
                recorder.get()?.meter?.samples(it.data, it.sampleRate, it.channelCount)
            }
        }
        val errors = object : JavaAudioDeviceModule.AudioRecordErrorCallback {
            override fun onWebRtcAudioRecordInitError(error: String) = recordingError()
            override fun onWebRtcAudioRecordStartError(code: JavaAudioDeviceModule.AudioRecordStartErrorCode, error: String) = recordingError()
            override fun onWebRtcAudioRecordError(error: String) = recordingError()
        }
        // A consumer with a different WebRTC version may lack M150's constructor. The ordinary
        // builder can still run on the shared worker and is subject to the same fallback deadline.
        fun standard() = JavaAudioDeviceModule.builder(appContext)
            .setSamplesReadyCallback(samples)
            .setAudioRecordErrorCallback(errors)
            .setUseHardwareAcousticEchoCanceler(false)
            .setUseHardwareNoiseSuppressor(false)
            .setAudioAttributes(attributes)
            .createAudioDeviceModule()
        return try {
            cameraAudioModule(appContext, attributes, samples, errors)
        } catch (_: ReflectiveOperationException) {
            standard()
        } catch (_: SecurityException) {
            standard()
        } catch (_: LinkageError) {
            standard()
        }
    }

    /** The microphone belongs to the standard pool. Only one player may take the microphone, even with several cameras visible. */
    class Recorder(val events: MicrophoneEvents) {
        val meter = MicrophoneMeter(events::onLevel)
        fun claim(): Boolean = recorder.compareAndSet(null, this)
        fun release() { recorder.compareAndSet(this, null) }
    }

    private val recorder = AtomicReference<Recorder?>()

    private fun recordingError() {
        recorder.get()?.events?.onRecordingError()
    }

    private fun dispose(p: Parts) {
        p.factory.dispose()
        p.audio.release()
        p.egl.release()
    }
}

/**
 * The device's sound, which libwebrtc turns on and off for its whole factory, so for every player at once: on while a
 * player that is to be heard is there. Off, it opens no audio output for the silent ones. Any thread.
 */
internal class Playout {
    private var heard = 0

    /** A player comes; [set] is its connection's switch. A new factory starts switched on, so each player says. */
    @Synchronized
    fun join(audible: Boolean, set: (Boolean) -> Unit) {
        set(heard > 0 || audible)
        if (audible) heard++
    }

    /** One that's there is heard from now on, or not any more. */
    @Synchronized
    fun change(audible: Boolean, set: (Boolean) -> Unit) {
        if (audible) {
            if (heard++ == 0) set(true)
        } else if (--heard == 0) set(false)
    }

    /** It goes, while its connection still works. */
    @Synchronized
    fun leave(audible: Boolean, set: (Boolean) -> Unit) {
        if (audible && --heard == 0) set(false)
    }
}

/**
 * A shared value made on the first [acquire] and kept [lingerMs] after the last [release], so one asked for again
 * soon is the same one. [later] runs a task after a delay, on any thread. Thread-safe.
 */
internal class Lingering<T : Any>(
    private val lingerMs: Long,
    private val make: () -> T,
    private val dispose: (T) -> Unit,
    private val later: (delayMs: Long, task: () -> Unit) -> Unit,
) {
    /** Written under the lock; read without it by [alive]. */
    @Volatile private var value: T? = null
    private var refs = 0

    /** Bumped by each [acquire] and each last [release]: a disposal scheduled before either is dropped. */
    private var generation = 0

    /** The value, made now if there is none (a throw from [make] keeps none and counts nothing). */
    @Synchronized
    fun acquire(): T {
        val v = value ?: make().also { value = it }
        refs++
        generation++
        return v
    }

    /** Gives one back; the last one disposes of the value [lingerMs] later, unless it's taken again meanwhile. */
    fun release() {
        val g = synchronized(this) {
            if (refs == 0 || --refs > 0) return
            ++generation
        }
        later(lingerMs) { expire(g) }
    }

    /** Under the lock, so an [acquire] meanwhile waits for the old value to go before it makes a new one. */
    @Synchronized
    private fun expire(g: Int) {
        if (g != generation || refs > 0) return
        val v = value ?: return
        value = null
        dispose(v)
    }

    /**
     * True while a value is kept. Never waits: while one is being made (under the lock, which may take a while), it is
     * false until it's there, so a caller on the main thread isn't held up by a make on another thread.
     */
    val alive: Boolean get() = value != null

    companion object {
        /** Runs each task on a daemon thread named [name] that sleeps the delay first, then ends. */
        fun thread(name: String): (Long, () -> Unit) -> Unit = { delayMs, task ->
            Thread({
                try {
                    Thread.sleep(delayMs)
                    task()
                } catch (_: InterruptedException) {
                }
            }, name).apply { isDaemon = true }.start()
        }
    }
}
