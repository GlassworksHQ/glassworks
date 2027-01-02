package dev.glassworks.sendspin

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Process
import dev.glassworks.syncedaudio.AudioSink
import dev.glassworks.syncedaudio.AudioTrackSink
import dev.glassworks.syncedaudio.PcmChunk
import dev.glassworks.syncedaudio.PcmFormat
import dev.glassworks.syncedaudio.PlaybackScheduler
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A native [Sendspin](https://github.com/Sendspin/spec) player for Music Assistant:
 * Music Assistant sees the device as one of its own players and plays to it in sync with the others.
 * [start] runs it on threads of its own until [stop]. Every method is safe from any thread. [setVolume],
 * [setMuted], [restartSession] and [onFlacSettingChanged] block on the server's socket: don't call them
 * from the main thread. [stop] blocks for up to
 * about 2.5 s, but does its network I/O on a thread of its own, so the main thread may call it.
 *
 * - The player connects to the server: `_sendspin-server._tcp` via mDNS, else Music Assistant's
 *   default port on the Home Assistant host (`ws://<host>:8927/sendspin`), or [Settings.server].
 *   It reconnects with exponential backoff (1 s to 60 s), and at once when the network comes back.
 * - Pairing: the server pairs with the [pairingToken] (Home Assistant hands it to Music Assistant), or
 *   plays without pairing when [Settings.unpairedAccess] allows it.
 * - Audio: FLAC (preferred, decoded by MediaCodec) or PCM, 48 kHz stereo, scheduled against the
 *   server's clock onto an `AudioTrack` (USAGE_MEDIA). If FLAC keeps failing, the player reconnects
 *   offering PCM only (see [statusText]).
 *
 * Its secrets, volume and pairings are in the [SsStore] it is given. Logs use the tag `Glassworks.Sendspin`
 * and never contain a key or token.
 */
public class SendspinPlayer internal constructor(
    context: Context,
    internal val store: SsStore,
    /** How the player introduces itself to the server. */
    public val identity: Identity,
    private val settings: Settings,
    private val homeAssistantUrl: () -> String?,
    private val onStatusChanged: () -> Unit,
    private val connect: (url: String, hello: SsHelloInfo, hooks: SsPlayerHooks) -> SsConnection,
    private val newPipeline: (out: PcmOutput, onFlacFailed: (String) -> Unit) -> AudioPipeline,
    private val newSink: () -> AudioSink,
) {
    /**
     * A player that keeps its secrets and pairings in [store] and reads [settings] at each connection.
     * [homeAssistantUrl] gives Home Assistant's base URL (`http://homeassistant.local:8123`), or null:
     * Music Assistant usually runs on the same host, so it is the last address tried. [onStatusChanged]
     * runs on the player's threads when [statusText], [status], [volume] or [muted] may have changed.
     */
    public constructor(
        context: Context,
        store: SsStore,
        identity: Identity,
        settings: Settings,
        homeAssistantUrl: () -> String? = { null },
        onStatusChanged: () -> Unit = {},
    ) : this(
        context, store, identity, settings, homeAssistantUrl, onStatusChanged,
        connect = { url, hello, hooks -> SendspinSession(url, store, hello, { settings.unpairedAccess }, hooks) },
        newPipeline = { out, onFlacFailed -> AudioPipeline(out, { MediaCodecFlacDecoder() }, onFlacFailed) },
        newSink = { AudioTrackSink() },
    )

    /** How the player introduces itself in `client/hello`. Music Assistant shows these. */
    public data class Identity(
        /** The player's name, as Music Assistant lists it. */
        public val name: String,
        /** The device's model. */
        public val productName: String,
        /** The device's maker. */
        public val manufacturer: String,
        /** The app and its version, such as `My Panel 1.2.0`. */
        public val softwareVersion: String,
        /** The device's MAC address (`02:00:00:00:00:01`), or null. Sent only when it is one. */
        public val macAddress: String? = null,
    )

    /** What the player reads from the app's settings, at each connection. Read from the player's threads. */
    public interface Settings {
        /** [AUTO] to find the server, or `host[:port][/path]`, or a `ws://` URL. */
        public val server: String

        /** Offer FLAC before PCM. PCM only when false. */
        public val flac: Boolean

        /** Sendspin's unpaired access: a server may play to the player without pairing. */
        public val unpairedAccess: Boolean
    }

    /** Where the connection to the server stands. */
    public enum class Phase {
        /** Opening the socket. */
        CONNECTING,
        /** In the Noise handshake. */
        HANDSHAKE,
        /** Connected, and waiting to be paired or let in by the server. */
        HELD,
        /** Pairing with the server. */
        PAIRING,
        /** Connected and ready to play. */
        READY,
        /** Playing a stream. */
        PLAYING,
        /** Not connected. */
        CLOSED,
    }

    /** The connection's state, as [status] gives it. */
    public data class Status(
        /** Where the connection stands. */
        public val phase: Phase,
        /** The server's name, once it said. */
        public val serverName: String? = null,
        /** The server's id, once it said. */
        public val serverId: String? = null,
        /** Whether the player is paired with this server. */
        public val paired: Boolean = false,
        /** Which key the handshake used. */
        public val psk: PskCategory? = null,
        /** The server's activities, from its activation. */
        public val activities: List<String> = emptyList(),
        /** The roles the server gave the player. */
        public val roles: List<String> = emptyList(),
        /** The name of the player's group on the server. */
        public val groupName: String? = null,
        /** Why the connection closed, when it did. */
        public val closeReason: String? = null,
        /** The codec of the active stream. */
        public val codec: String? = null,
    )

    /**
     * What the server says plays (Sendspin's metadata role), as [track] gives it. A field the server didn't send is
     * null.
     */
    public data class Track(
        /** The track's title. */
        public val title: String? = null,
        /** Its artist. */
        public val artist: String? = null,
        /** Its album. */
        public val album: String? = null,
        /** A link to its cover image (http or https), as the server gives it. */
        public val artworkUrl: String? = null,
        /** Where playback is in it, or null when the server didn't say. */
        public val progress: Progress? = null,
    )

    /**
     * Where playback is in a [Track]: [positionMs] at [atNanos] (`System.nanoTime`), moving at [speed] (1 at normal
     * speed, 0 while paused). [durationMs] is 0 when the length is unknown or endless, as for live radio.
     */
    public data class Progress(
        /** The position in milliseconds at [atNanos]. */
        public val positionMs: Long,
        /** The track's length in milliseconds, or 0. */
        public val durationMs: Long,
        /** How fast the position moves: 1 at normal speed, 0 while paused. */
        public val speed: Float,
        /** When [positionMs] was the position, on `System.nanoTime`'s clock. */
        public val atNanos: Long,
    ) {
        /** The position at [nanos] (`System.nanoTime`), within the track. */
        public fun positionAt(nanos: Long): Long {
            val p = positionMs + ((nanos - atNanos) / 1_000_000.0 * speed).toLong()
            return if (durationMs > 0) p.coerceIn(0, durationMs) else p.coerceAtLeast(0)
        }
    }

    /**
     * A transport command for the player's whole group (Sendspin's controller role), as Music Assistant carries it
     * out: [PAUSE] pauses every speaker in the group, [NEXT] skips the queue's track. [commands] says which the server
     * accepts now; [send] sends one.
     */
    public enum class Command(internal val wire: String) {
        /** Starts or resumes the group's playback. */
        PLAY("play"),
        /** Pauses it. */
        PAUSE("pause"),
        /** Stops it. */
        STOP("stop"),
        /** The next track. */
        NEXT("next"),
        /** The previous track (a server may restart the current one first). */
        PREVIOUS("previous");

        internal companion object { fun of(wire: String) = entries.firstOrNull { it.wire == wire } }
    }

    private val ctx = context.applicationContext
    @Volatile private var session: SsConnection? = null
    /** The run since the last [start], or null when stopped. Written only under this player's lock. */
    @Volatile private var current: Run? = null
    /**
     * Also held while [stop] clears [current]. A run's decode thread takes it, not the player's
     * lock, because [stop] joins that thread while it holds the player's lock.
     */
    private val outputLock = Any()
    @Volatile private var ducked = false
    @Volatile private var outputGain = 1f
    private val wake = Object()
    /** The connection's state. */
    @Volatile public var status: Status = Status(Phase.CLOSED); private set
    /**
     * The [Command]s the server accepts from this player now (its controller state), or none: not connected, a server
     * without the controller role, or one that gave it no commands. [onStatusChanged] runs when it changes.
     */
    @Volatile public var commands: Set<Command> = emptySet(); private set

    /**
     * Called on the audio thread with each block the player writes to its output: [count] interleaved 16-bit samples
     * in `samples`, before the volume and the gain. For a level meter; keep it quick, and don't keep the array. Null by
     * default.
     */
    @Volatile public var outputTap: ((samples: ShortArray, count: Int) -> Unit)? = null
    /** True once [start] has run, and never cleared. */
    @Volatile public var started: Boolean = false; private set
    @Volatile private var lastUrl: String? = null
    /** The server of the session that runs now, or null. */
    @Volatile private var activeUrl: String? = null
    @Volatile private var nowPlaying: String? = null
    // Under trackLock: the metadata role's state now, and one scheduled update at most (spec "Metadata").
    private val trackLock = Any()
    @Volatile private var trackNow: Track? = null
    private var trackNext: Pair<Long, Track>? = null
    /** Why FLAC is no longer offered this run (decoder failures), or null. */
    @Volatile private var flacFailure: String? = null
    /** The platform's FLAC decoder, or null if there is none (then only PCM is offered). */
    private val flacDecoder: String? by lazy { MediaCodecFlacDecoder.available() }

    /** FLAC first (spec: first is preferred), PCM as the fallback; PCM only when FLAC is off or failed. */
    private fun offeredFormats(): List<SsFormat> =
        if (settings.flac && flacFailure == null && flacDecoder != null) listOf(SsFormat.FLAC_48K_STEREO_16, SsFormat.PCM_48K_STEREO_16)
        else listOf(SsFormat.PCM_48K_STEREO_16)

    /** Built per connection: the formats can change between connections. */
    internal fun hello() = SsHelloInfo(
        name = identity.name,
        productName = identity.productName,
        manufacturer = identity.manufacturer,
        softwareVersion = identity.softwareVersion,
        macAddress = identity.macAddress?.lowercase()?.takeIf { MAC_RE.matches(it) },
        formats = offeredFormats(),
        bufferCapacity = BUFFER_CAPACITY,
    )

    /** The player's client id: its identity's public key, as the server knows it. */
    public val clientId: String get() = store.identity().peerId

    /** The version-0 pairing token, which the server pairs with. A credential: never log it. */
    public fun pairingToken(): String = SsCrypto.pairingToken(store.identity().publicKey, store.pairingPsk())

    /** False while a pairing token would be for a stand-in identity ([SsStore.secretsReadable]). */
    public val pairingReady: Boolean get() = store.secretsReadable()

    /**
     * One [start] to its [stop], with what its threads own. Once it is no longer [current], its
     * threads exit and its sessions can reach only its own (closed) pipeline, even if a reader is
     * still busy: a quick stop and start can't let the old run act on the new one. The pipeline
     * reaches its scheduler only while its run is current.
     *
     * The output is the run's too (#109): its own [sink] and [scheduler], used only by its audio
     * thread, which closes the sink when it exits. An audio thread still stuck in the sink after
     * [stop] gave up on it (AudioTrack creation or a write) holds only its own track, and releases
     * it when it comes back. It can't keep, write into or close the next run's track.
     */
    private inner class Run {
        val sink = TappedSink(newSink()) { outputTap }
        val scheduler = PlaybackScheduler(sink, { session?.timeFilter?.snapshot ?: EMPTY }).apply {
            outputDelayUs = store.outputDelayMs * 1000L
        }
        val pipeline = newPipeline(outputFor(this)) { reason -> onFlacFailed(this, reason) }
        val hooks = hooksFor(this)
        @Volatile var backoffMs = 1_000L
        val connThread = Thread({ connectLoop(this) }, "ss-conn").apply { isDaemon = true }
        val audioThread = Thread({ audioLoop(this) }, "ss-audio").apply { isDaemon = true }
        val statsThread = Thread({ statsLoop(this) }, "ss-stats").apply { isDaemon = true }
        var netCallback: ConnectivityManager.NetworkCallback? = null
    }

    /** Runs [block] under the lock [start] and [stop] take, and only while [r] is the current run. */
    private inline fun ifCurrent(r: Run, block: () -> Unit): Boolean =
        synchronized(this) { (current === r).also { if (it) block() } }

    /** [ifCurrent] for [r]'s decode thread, under [outputLock]. */
    private inline fun ifOutputCurrent(r: Run, block: () -> Unit): Boolean =
        synchronized(outputLock) { (current === r).also { if (it) block() } }

    /** [r]'s scheduler as its pipeline sees it: a decode thread still busy after [stop] can't start or feed a stream. */
    private fun outputFor(r: Run) = object : PcmOutput {
        override fun start(f: SsFormat) { ifOutputCurrent(r) { r.scheduler.start(PcmFormat(f.sampleRate, f.channels)) } }
        override fun push(c: PcmChunk) { ifOutputCurrent(r) { r.scheduler.push(c) } }
        override fun clear(fromUs: Long?) { ifOutputCurrent(r) { r.scheduler.clear(fromUs) } }
        override fun end() { ifOutputCurrent(r) { r.scheduler.end() } }
    }

    /** The state in one line of at most 255 characters, such as `playing from Music Assistant (FLAC): Artist – Title`. */
    public fun statusText(): String {
        if (current == null) return "off"
        val s = status
        val server = s.serverName ?: "server"
        val note = flacFailure?.let { "; FLAC off, using PCM: $it" } ?: ""
        return (when (s.phase) {
            Phase.CONNECTING, Phase.HANDSHAKE -> "connecting"
            Phase.CLOSED -> "disconnected" + (s.closeReason?.let { " ($it)" } ?: "")
            Phase.HELD -> "waiting for pairing or approval by $server"
            Phase.PAIRING -> "pairing with $server"
            Phase.READY -> if (s.paired) "ready, paired with $server" else "ready, unpaired guest of $server"
            Phase.PLAYING -> "playing from $server" + (s.codec?.let { " (${it.uppercase()})" } ?: "") + (nowPlaying?.let { ": $it" } ?: "")
        } + note).take(255)
    }

    /** Starts the player, unless it runs. It connects on a thread of its own. */
    @Synchronized public fun start() {
        if (current != null) return
        started = true
        store.identity(); store.pairingPsk() // create both before HA asks for the token
        SsLog.i("Sendspin player starting (client id $clientId)")
        SsLog.i("FLAC decoder: ${flacDecoder ?: "none"}; offering ${offeredFormats().joinToString { it.codec }}")
        val r = Run()
        synchronized(outputLock) { current = r }
        // After [current] is set: a gain change that ran before it is read here, and one after it reaches r.sink.
        applyGain()
        r.audioThread.start(); r.connThread.start(); r.statsThread.start()
        // After a Wi-Fi drop, reconnect as soon as the network is back instead of waiting out the
        // back-off (which grows to 60 s): a wedged link left the player silent for a minute or more.
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        r.netCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (session != null) return
                SsLog.i("Network is back: reconnecting now")
                r.backoffMs = 1_000L
                synchronized(wake) { wake.notifyAll() }
            }
        }.also { cb -> runCatching { cm?.let { Compat.registerNetworkCallback(it, cb) } } }
    }

    /**
     * Stops the player and waits up to about 2.5 s for its connection and audio to close. Tells the server
     * why: `user_request` when the person turned it off, `shutdown` when the app stops. Safe from any thread,
     * and blocking; its network I/O runs on a thread of its own, so the main thread may call it.
     */
    @Synchronized public fun stop(reason: String = "user_request") {
        val r = current ?: return
        synchronized(outputLock) { current = null }
        nowPlaying = null // the stopped run's stream/end can come too late to clear it
        clearTrack()
        commands = emptySet()
        r.netCallback?.let { cb -> runCatching { ctx.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        var interrupted = session?.let { closeOffThisThread(it, reason) } ?: false
        session = null
        activeUrl = null
        synchronized(wake) { wake.notifyAll() }
        // The connection thread is not joined: it may sit in mDNS discovery or a socket read, and
        // once the run is no longer current it can't reach the next one.
        r.connThread.interrupt(); r.audioThread.interrupt(); r.statsThread.interrupt()
        r.pipeline.close()
        r.scheduler.end()
        // The audio thread closes its run's sink; let it, so the next run's track usually opens after
        // this one is gone. If it is stuck, it releases the track itself when it comes back.
        try { r.audioThread.join(1_000) } catch (_: InterruptedException) { interrupted = true }
        status = Status(Phase.CLOSED)
        onStatusChanged()
        // Passed on only now, so neither wait above cuts the cleanup short.
        if (interrupted) Thread.currentThread().interrupt()
    }

    /**
     * Sends the goodbye and closes the socket on a thread of its own, and waits for it (at most
     * [CLOSE_WAIT_MS]). [stop] runs on the main thread when the app's service stops, and Android
     * refuses network I/O there. If the close is still running after the wait (a write that is
     * stuck), the connection is dropped so the socket doesn't outlive [stop]. Returns whether the
     * caller was interrupted while it waited.
     */
    private fun closeOffThisThread(s: SsConnection, reason: String): Boolean {
        val closer = Thread({ s.close(reason) }, "ss-close").apply { isDaemon = true; start() }
        var interrupted = false
        try {
            closer.join(CLOSE_WAIT_MS)
        } catch (_: InterruptedException) {
            interrupted = true
        }
        if (closer.isAlive) s.abort()
        return interrupted
    }

    /**
     * Reconnects, so the server sees a changed [Settings.server] or [Settings.unpairedAccess]. Safe from any
     * thread, but blocking (it says goodbye and waits up to 1 s for the server to hang up): don't call it
     * from the main thread.
     */
    public fun restartSession() { session?.close("restart") }

    /**
     * Call when [Settings.flac] changed: it reconnects, and turning FLAC on also retries it after a failure.
     * Blocking like [restartSession]: don't call it from the main thread.
     */
    public fun onFlacSettingChanged() {
        if (settings.flac) { flacFailure = null; current?.pipeline?.resetFlacFailure() }
        onStatusChanged()
        restartSession()
    }

    /** FLAC kept failing in [r]: offer PCM only from the next client/hello, and reconnect [r]'s session now to get there. */
    private fun onFlacFailed(r: Run, reason: String) {
        var first = false
        ifOutputCurrent(r) { if (flacFailure == null) { flacFailure = reason.take(120); first = true } }
        if (!first) return
        SsLog.w("FLAC failed ($reason): reconnecting with PCM only")
        onStatusChanged()
        Thread({
            val s = synchronized(this@SendspinPlayer) { session.takeIf { current === r } }
            s?.close("restart")
        }, "ss-restart").apply { isDaemon = true; start() }
    }

    /** Silences the output while [d] (a voice assistant speaks), and stays in sync with the group. */
    public fun setDucked(d: Boolean): Unit = synchronized(gainLock) {
        if (ducked == d) return
        ducked = d
        applyGain()
    }

    /**
     * A gain over the player's own volume, 0 to 1: the host's master volume, for a device whose volume Android keeps
     * fixed. The server isn't told: the player's volume stays as it set it. Safe from any thread.
     */
    public fun setOutputGain(gain: Float) {
        outputGain = gain.coerceIn(0f, 1f)
        applyGain()
    }

    /**
     * The gain's inputs are read and the sink set in one step, so overlapping changes (a duck and a volume change)
     * can't leave an older gain on the output last.
     */
    private val gainLock = Any()

    private fun applyGain(): Unit = synchronized(gainLock) {
        current?.sink?.setGain(gain(store.volume, store.muted, ducked, outputGain))
    }

    // ------------------------------------------------------------------ threads

    /** Exits once [r] is stopped: the stop may land anywhere, and the interrupt may not reach it. */
    private fun connectLoop(r: Run) {
        while (current === r) {
            val url = resolveUrl()
            if (url == null) {
                SsLog.w("No Sendspin server known yet (no mDNS answer, Home Assistant not found); retrying")
                if (!sleep(r, 10_000)) break
                continue
            }
            val s = connect(url, hello(), r.hooks)
            // stop() closes the session it finds; a session published after that must not run.
            if (!ifCurrent(r) { session = s; activeUrl = url }) return
            SsLog.i("Connecting to $url")
            val res = s.run()
            val stillCurrent = ifCurrent(r) {
                session = null
                activeUrl = null
                clearTrack() // the metadata was the session's
                commands = emptySet() // and so was the controller state
                status = s.status()
                if (res.established) lastUrl = url else if (url == lastUrl) lastUrl = null
            }
            if (!stillCurrent) return
            onStatusChanged()
            r.backoffMs = if (res.activated) 1_000L else minOf(r.backoffMs * 2, 60_000L)
            SsLog.i("Disconnected (${res.reason}); reconnecting in ${r.backoffMs / 1000} s")
            if (!sleep(r, r.backoffMs)) break
        }
    }

    private fun sleep(r: Run, ms: Long): Boolean {
        synchronized(wake) { if (current === r) try { wake.wait(ms) } catch (_: InterruptedException) { return false } }
        return current === r
    }

    private fun audioLoop(r: Run) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val owns = { current === r }
        try {
            while (owns()) {
                if (!r.scheduler.step(owns)) r.scheduler.awaitWork(200)
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            SsLog.w("audio thread failed", t)
        } finally {
            // The run's own output, so always: also after [stop] gave up waiting for this thread,
            // and when a step left because the run stopped during the sink's open (the track it
            // just created is not the scheduler's yet).
            r.scheduler.end()
            r.sink.close()
        }
    }

    /** Every 10 s while streaming: the sync figures (docs/sendspin.md "Measuring"). */
    private fun statsLoop(r: Run) {
        var prev = r.scheduler.stats()
        var prevD = r.pipeline.stats()
        try {
            while (current === r) {
                Thread.sleep(10_000)
                val s = session ?: continue
                val st = r.scheduler.stats()
                val d = r.pipeline.stats(resetMax = true)
                if (r.scheduler.isActive) {
                    val frames = d.decodedFrames - prevD.decodedFrames
                    SsLog.i(
                        String.format(
                            java.util.Locale.ROOT,
                            "decode: %s %.0f kbit/s on the wire | FLAC frames %d, decoder latency avg %.0f µs max %.1f ms, errors %d, dropped %d",
                            s.status().codec ?: "-", (d.wireBytes - prevD.wireBytes) * 8 / 10_000.0,
                            frames, if (frames > 0) (d.decodeNs - prevD.decodeNs) / 1000.0 / frames else 0.0,
                            d.maxDecodeNs / 1e6, d.decodeErrors - prevD.decodeErrors, d.droppedFrames - prevD.droppedFrames,
                        )
                    )
                    val f = s.timeFilter.snapshot
                    SsLog.i(
                        String.format(
                            java.util.Locale.ROOT,
                            "sync: offset %.3f ms ±%.0f µs drift %.2f ppm%s | err %.0f µs (smoothed %.0f) buffer %.0f ms | per 10 s: +%d/-%d frames, snaps %d/%d, underrun blocks %d, late chunks %d, chunks %d",
                            f.offset / 1000, f.offsetStdDevUs, f.drift * 1e6, if (f.useDrift) "" else " (unused)",
                            st.lastErrUs, st.smoothErrUs, st.bufferedMs,
                            st.duplicated - prev.duplicated, st.dropped - prev.dropped,
                            st.snapsEarly - prev.snapsEarly, st.snapsLate - prev.snapsLate,
                            st.underrunBlocks - prev.underrunBlocks, st.lateChunks - prev.lateChunks, st.chunks - prev.chunks,
                        )
                    )
                }
                prev = st
                prevD = d
            }
        } catch (_: InterruptedException) {}
    }

    // ------------------------------------------------------------------ server address

    private fun resolveUrl(): String? {
        val setting = settings.server.trim()
        if (!setting.equals(AUTO, ignoreCase = true) && setting.isNotEmpty()) return normalize(setting)
        lastUrl?.let { return it }
        discover()?.let { return it }
        val host = homeAssistantUrl()?.let { runCatching { URI(it).host }.getOrNull() } ?: return null
        return "ws://${if (host.contains(':')) "[$host]" else host}:$DEFAULT_SERVER_PORT$DEFAULT_PATH"
    }

    private fun normalize(s: String): String = when {
        s.startsWith("ws://") -> s
        s.contains("://") -> s // other schemes fail in WsClient with a clear message
        else -> {
            val hasPort = Regex(":[0-9]+(/|$)").containsMatchIn(s.substringAfterLast(']'))
            val hostPort = if (hasPort) s.substringBefore('/') else "${s.substringBefore('/')}:$DEFAULT_SERVER_PORT"
            "ws://$hostPort" + (s.substringAfter('/', "").let { if (it.isEmpty()) DEFAULT_PATH else "/$it" })
        }
    }

    /** `_sendspin-server._tcp` with its `path` TXT (spec "Client Initiated Connections"); 3 s budget. */
    private fun discover(): String? {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val found = CountDownLatch(1)
        var result: String? = null
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) { found.countDown() }
            override fun onServiceResolved(info: NsdServiceInfo) {
                val addr = info.host
                val path = info.attributes["path"]?.toString(Charsets.UTF_8)?.takeIf { it.startsWith("/") } ?: DEFAULT_PATH
                if (addr != null && !addr.isLoopbackAddress && !addr.isAnyLocalAddress) {
                    val h = addr.hostAddress?.let { if (it.contains(':')) "[${it.substringBefore('%')}]" else it }
                    result = "ws://$h:${info.port}$path"
                }
                found.countDown()
            }
        }
        val discoveryListener = object : NsdManager.DiscoveryListener {
            @Volatile var resolving = false
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { found.countDown() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                if (resolving) return
                resolving = true
                try { nsd.resolveService(info, resolveListener) } catch (e: Exception) { found.countDown() }
            }
        }
        return try {
            nsd.discoverServices("_sendspin-server._tcp", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            found.await(3, TimeUnit.SECONDS)
            result?.also { SsLog.i("Found Sendspin server via mDNS: $it") }
        } catch (e: Exception) {
            null
        } finally {
            try { nsd.stopServiceDiscovery(discoveryListener) } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------ session hooks

    /**
     * The hooks of [r]'s sessions. Streams go to [r]'s own pipeline, so a stopped run's late call
     * lands in its closed pipeline. Status, metadata, volume, mute and output delay from a stopped
     * run are dropped.
     */
    private fun hooksFor(r: Run) = object : SsPlayerHooks {
        // Everything goes through the pipeline, in order: it decodes off the network and audio threads.
        override fun onStreamStart(format: SsFormat, codecHeader: ByteArray?) { r.pipeline.start(format, codecHeader) }
        override fun onStreamClear(fromTimestampUs: Long?) { r.pipeline.clear(fromTimestampUs) }
        override fun onStreamEnd() { r.pipeline.end(); ifCurrent(r) { nowPlaying = null } }
        override fun onAudio(chunk: SsAudioChunk, receivedNanos: Long) { r.pipeline.audio(chunk) }

        override fun onVolume(volume: Int) { if (ifCurrent(r) { store.volume = volume; applyGain() }) onStatusChanged() }
        override fun onMute(muted: Boolean) { if (ifCurrent(r) { store.muted = muted; applyGain() }) onStatusChanged() }
        override fun onOutputDelay(ms: Int) {
            if (ifCurrent(r) { store.outputDelayMs = ms; r.scheduler.outputDelayUs = ms * 1000L }) SsLog.i("Output delay set to $ms ms")
        }

        override fun playerState() = SsPlayerState(
            volume = store.volume,
            muted = store.muted,
            outputDelayMs = store.outputDelayMs,
            requiredLeadTimeMs = REQUIRED_LEAD_TIME_MS,
            minBufferMs = MIN_BUFFER_MS,
        )

        override fun onMetadata(track: Track, atNanos: Long) {
            val np = listOfNotNull(track.artist, track.title).joinToString(" – ").takeIf { it.isNotEmpty() }
            var changed = false
            val current = ifCurrent(r) {
                if (np != nowPlaying) { nowPlaying = np; changed = true }
                synchronized(trackLock) { scheduleTrack(track, atNanos, System.nanoTime()) }
            }
            if (changed) SsLog.i("Now playing: ${np ?: "-"}")
            if (current) onStatusChanged()
        }

        override fun onController(commands: Set<Command>) {
            if (ifCurrent(r) { this@SendspinPlayer.commands = commands }) onStatusChanged()
        }

        override fun onStatus(status: Status) {
            if (ifCurrent(r) { this@SendspinPlayer.status = status }) onStatusChanged()
        }
    }

    /**
     * Sends [command] to the server for the player's group: true once it is sent, false when the server doesn't accept
     * it now (it isn't in [commands]) or there's no connection. Music Assistant's answer comes back as the stream and
     * [track] change. Safe from any thread, but blocking (it writes to the server's socket): don't call it from the
     * main thread.
     */
    public fun send(command: Command): Boolean = session?.command(command) ?: false

    /** Sets the volume (0 to 100) and tells the server. Safe from any thread, but blocking (it writes to the server's socket): don't call it from the main thread. */
    public fun setVolume(volume: Int) { store.volume = volume.coerceIn(0, 100); applyGain(); session?.sendState() }

    /** Mutes or unmutes and tells the server. Safe from any thread, but blocking (it writes to the server's socket): don't call it from the main thread. */
    public fun setMuted(muted: Boolean) { store.muted = muted; applyGain(); session?.sendState() }

    /** The volume, 0 to 100, as the server or [setVolume] last set it. */
    public val volume: Int get() = store.volume

    /** What plays now (`artist – title`), or null. */
    public val nowPlayingText: String? get() = nowPlaying

    /**
     * What the server says plays now, with its album, cover link and position, or null while it hasn't said (or the
     * server gave the player no metadata role). A scheduled update shows here once its time comes; [onStatusChanged]
     * runs when the server sends one, not when it takes effect. Safe from any thread, and never blocks on the network.
     */
    public val track: Track? get() = synchronized(trackLock) {
        trackNext?.let { (at, t) -> if (System.nanoTime() - at >= 0) { trackNow = t; trackNext = null } }
        trackNow
    }

    /** When the pending metadata takes effect on the System.nanoTime clock, or null if none is pending. */
    public val nextTrackAtNanos: Long? get() = synchronized(trackLock) { trackNext?.first }

    private fun clearTrack() = synchronized(trackLock) { trackNow = null; trackNext = null }

    /**
     * The metadata role's next state, at [now] (`System.nanoTime`), under [trackLock]. A held update whose time has come
     * applies first, whether or not anything read [track] since: the next message must not drop it. Then a future
     * time holds [track] as the scheduled update, replacing any held one; a past or present one applies now and drops
     * the held one.
     */
    internal fun scheduleTrack(track: Track, atNanos: Long, now: Long) {
        trackNext?.let { (at, t) -> if (now - at >= 0) { trackNow = t; trackNext = null } }
        if (atNanos - now > 0) trackNext = atNanos to track
        else { trackNow = track; trackNext = null }
    }

    /** The server of the session that runs now, or null between sessions. */
    public val serverUrl: String? get() = activeUrl

    /** Whether the server or [setMuted] muted the player. */
    public val muted: Boolean get() = store.muted
    /** Tests: whether the current run's scheduler is playing a stream. */
    internal val outputActive: Boolean get() = current?.scheduler?.isActive == true

    /** The server's defaults. */
    public companion object {
        /** The session waits up to 1 s for the server to hang up after the goodbye; allow for that. */
        private const val CLOSE_WAIT_MS = 1_500L
        /** [Settings.server] that finds the server: mDNS, then Music Assistant on the Home Assistant host. */
        public const val AUTO: String = "auto"
        /** Music Assistant's Sendspin port. */
        public const val DEFAULT_SERVER_PORT: Int = 8927
        /** Music Assistant's Sendspin path. */
        public const val DEFAULT_PATH: String = "/sendspin"
        /**
         * Bytes of encoded chunks (+ headers) the server may have outstanding: ~7.8 s of PCM, ~15 s
         * of typical FLAC (decoded eagerly: ≤ ~3 MB of PCM in the jitter buffer).
         */
        internal const val BUFFER_CAPACITY = 1_500_000
        /** AudioTrack creation (~50 ms) + its 100 ms buffer + network, with margin. */
        internal const val REQUIRED_LEAD_TIME_MS = 300
        /** Wi-Fi jitter allowance for live streams. */
        internal const val MIN_BUFFER_MS = 200
        private val MAC_RE = Regex("^([0-9a-f]{2}:){5}[0-9a-f]{2}$")
        private val EMPTY = TimeFilter.Snapshot(0.0, 0.0, 0, false, 0, Double.POSITIVE_INFINITY)
    }
}

/** The output's gain: the player's volume on the spec's curve, under the host's [outputGain]; 0 while muted or ducked. */
internal fun gain(volume: Int, muted: Boolean, ducked: Boolean, outputGain: Float): Float =
    if (ducked || muted) 0f else amplitude(volume) * outputGain.coerceIn(0f, 1f)

/** Sendspin's volume curve (spec): `amplitude = (volume / 100)^1.5`. */
internal fun amplitude(volume: Int): Float = Math.pow(volume.coerceIn(0, 100) / 100.0, 1.5).toFloat()

/** Feeds [tap] the samples [inner] accepted, before the scheduler reuses the buffer. */
internal class TappedSink(private val inner: AudioSink, private val tap: () -> ((ShortArray, Int) -> Unit)?) : AudioSink by inner {
    private var channels = 2

    override fun open(sampleRate: Int, channels: Int) {
        this.channels = channels.coerceAtLeast(1)
        inner.open(sampleRate, channels)
    }

    override fun write(buf: ShortArray, frames: Int): Int {
        val written = inner.write(buf, frames)
        if (written > 0) tap()?.let { t ->
            try { t(buf, written * channels) } catch (e: Exception) { SsLog.w("output tap failed", e) }
        }
        return written
    }
}
