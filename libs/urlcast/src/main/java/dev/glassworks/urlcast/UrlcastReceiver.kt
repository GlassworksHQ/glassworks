package dev.glassworks.urlcast

import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * A receiver for the FCast protocol, versions 2 and 3. Senders find it over mDNS ([SERVICE_TYPE] on [PORT]: announce
 * it yourself, with Android's `NsdManager`), connect, and send it a URL to play, then pause, seek, change the volume
 * and so on. [Listener] hands you each request; playing it is yours. Tell the receiver how playback goes with
 * [playbackChanged] and [volumeChanged], and it keeps every connected sender up to date.
 *
 * Anyone on the network can connect: the protocol has no pairing and no passwords before version 4, which this
 * doesn't speak. Decide in [Listener.onPlay] what you're willing to play.
 *
 * @param name what senders show for this device.
 * @param appName and [appVersion] tell version 3 senders what's receiving.
 * @param maxSenders how many senders may be connected at once. One more replaces the one connected longest, so a
 *   sender that vanished without closing its connection never blocks the next.
 */
public class UrlcastReceiver(
    private val name: String,
    private val listener: Listener,
    private val appName: String = "Glassworks",
    private val appVersion: String = "",
    private val maxSenders: Int = 8,
) {
    init {
        require(maxSenders > 0) { "maxSenders must be positive" }
    }

    /** What senders ask for. Calls come on one thread, in the order they arrived, with no locks held. */
    public interface Listener {
        /** Play this, replacing whatever is playing. */
        public fun onPlay(request: PlayRequest)
        /** Pause where it is. */
        public fun onPause() {}
        /** Carry on from where it paused. */
        public fun onResume() {}
        /** Stop and close the player. */
        public fun onStop() {}
        /** Jump to [seconds] into the item. */
        public fun onSeek(seconds: Double) {}
        /** Set the volume, 0 to 1. Report the volume you end up at with [volumeChanged]. */
        public fun onSetVolume(volume: Double) {}
        /** Play at [speed] times normal speed: 1 is normal, and it's always above 0. */
        public fun onSetSpeed(speed: Double) {}
        /** Play item [index] of the playlist that's playing. */
        public fun onSetPlaylistItem(index: Int) {}
        /** A sender connected, introduced itself or left. */
        public fun onSendersChanged(senders: List<Sender>) {}
    }

    private val lock = Any()
    private var server: ServerSocket? = null
    private var events: ExecutorService? = null
    private var acceptor: Thread? = null // guarded by lock, like server
    private val connections = ArrayList<Connection>() // oldest first
    private var nextId = 1
    private var playing: PlayRequest? = null
    private var playback: Playback = Playback.IDLE
    private var volume: Double? = null

    /** The senders connected now. */
    public val senders: List<Sender> get() = synchronized(lock) { connections.map { it.sender() } }

    /**
     * Starts listening on [port] (0 picks a free one) and returns the port. [bind] limits it to one address; null
     * listens on all of them.
     */
    public fun start(port: Int = PORT, bind: InetAddress? = null): Int = synchronized(lock) {
        check(server == null) { "already started" }
        val s = ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(bind, port), 8)
        }
        server = s
        events = Executors.newSingleThreadExecutor { r -> Thread(r, "urlcast-events").apply { isDaemon = true } }
        acceptor = Thread({ accept(s) }, "urlcast-accept").apply { isDaemon = true; start() }
        s.localPort
    }

    /** Stops listening and drops every sender. Events already queued still reach the listener. */
    public fun stop() {
        val a: Thread?
        val (s, open, e) = synchronized(lock) {
            a = acceptor.also { acceptor = null }
            Triple(server.also { server = null }, connections.toList().also { connections.clear() }, events.also { events = null })
        }
        try {
            try { s?.close() } catch (_: IOException) {}
            // The socket is only really closed once the accept thread has let go of it (on Linux, close() returns
            // first): wait, so a start right after can listen on the same port.
            if (a != null && a !== Thread.currentThread()) {
                try { a.join(1_000) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            }
        } finally {
            for (c in open) c.close()
            e?.shutdown()
        }
    }

    /** Tells senders where playback is. Call it when the state changes, and every second or so while playing. */
    public fun playbackChanged(playback: Playback): Unit = synchronized(lock) {
        this.playback = playback
        for (c in connections.toList()) c.send(PLAYBACK_UPDATE, Codec.playbackJson(playback, c.version, now()))
    }

    /** Tells senders the volume, 0 to 1: after [Listener.onSetVolume], or when it changes on the device. */
    public fun volumeChanged(volume: Double): Unit = synchronized(lock) {
        val v = volume.coerceIn(0.0, 1.0)
        this.volume = v
        for (c in connections.toList()) c.send(VOLUME_UPDATE, Codec.volumeJson(v, now()))
    }

    /** Tells senders playback failed, in words they can show. */
    public fun playbackError(message: String): Unit = synchronized(lock) {
        for (c in connections.toList()) c.send(PLAYBACK_ERROR, Codec.errorJson(message))
    }

    /**
     * Tells senders what's playing now, when it changed without them: something else started playing, or it
     * stopped (null). A sender's own [Listener.onPlay] and [Listener.onStop] already do this.
     */
    public fun nowPlaying(request: PlayRequest?): Unit = synchronized(lock) {
        playing = request
        sendPlayUpdate()
    }

    /** Tells the senders that subscribed to it that a media item started, ended or changed. */
    public fun mediaItemEvent(event: MediaItemEvent, item: MediaItem): Unit = synchronized(lock) {
        for (c in connections.toList()) if (event.wire in c.events) c.send(EVENT, Codec.mediaEventJson(event, item, now()))
    }

    /**
     * Tells the senders that subscribed to [key] (a DOM key name, such as `ArrowLeft` or `Enter`) that it went down
     * or up, and whether the device [handled] it itself.
     */
    public fun keyEvent(down: Boolean, key: String, repeat: Boolean = false, handled: Boolean = false): Unit = synchronized(lock) {
        for (c in connections.toList()) {
            if (key in (if (down) c.keysDown else c.keysUp)) c.send(EVENT, Codec.keyEventJson(down, key, repeat, handled, now()))
        }
    }

    private fun accept(s: ServerSocket) {
        while (true) {
            val socket = try { s.accept() } catch (_: IOException) { return }
            val c: Connection
            val dropped: Connection?
            synchronized(lock) {
                if (server !== s) { // stopped while this one was connecting
                    try { socket.close() } catch (_: IOException) {}
                    return
                }
                dropped = if (connections.size >= maxSenders) connections.removeAt(0) else null
                c = Connection(socket, nextId++)
                connections += c
                c.send(VERSION, Codec.versionJson(PROTOCOL_VERSION)) // first, before anything else on the connection
                sendersChanged()
            }
            dropped?.close()
            c.start()
        }
    }

    private fun onPacket(c: Connection, opcode: Int, body: ByteArray) {
        val json = if (body.isEmpty()) null else try {
            JSONObject(String(body, Charsets.UTF_8))
        } catch (_: JSONException) {
            return // not JSON: a broken packet, skipped like one we don't know
        }
        try {
            when (opcode) {
                PLAY -> {
                    val request = Codec.play(json ?: return)
                    synchronized(lock) {
                        if (c.closed) return
                        playing = request
                        emit { onPlay(request) }
                        sendPlayUpdate()
                    }
                }
                PAUSE -> event(c) { onPause() }
                RESUME -> event(c) { onResume() }
                STOP -> synchronized(lock) {
                    if (c.closed) return
                    playing = null
                    emit { onStop() }
                    sendPlayUpdate()
                }
                SEEK -> json?.double("time")?.let { t -> event(c) { onSeek(t) } }
                SET_VOLUME -> json?.double("volume")?.let { v -> event(c) { onSetVolume(v.coerceIn(0.0, 1.0)) } }
                SET_SPEED -> json?.double("speed")?.takeIf { it > 0 }?.let { s -> event(c) { onSetSpeed(s) } }
                SET_PLAYLIST_ITEM -> json?.int("itemIndex")?.let { i -> event(c) { onSetPlaylistItem(i) } }
                VERSION -> onVersion(c, json?.long("version") ?: return)
                PING -> c.send(PONG, null)
                INITIAL -> synchronized(lock) {
                    if (c.closed || json == null) return
                    c.displayName = json.string("displayName")
                    c.appName = json.string("appName")
                    c.appVersion = json.string("appVersion")
                    sendersChanged()
                }
                SUBSCRIBE_EVENT, UNSUBSCRIBE_EVENT -> {
                    val (type, keys) = Codec.subscription(json ?: return)
                    synchronized(lock) { c.subscribe(opcode == SUBSCRIBE_EVENT, type, keys) }
                }
                // Pong, the receiver's own messages, version 4's and ones newer than that: nothing to do.
            }
        } catch (_: JSONException) {
            // A field of the wrong type: the packet is skipped.
        }
    }

    private fun onVersion(c: Connection, theirs: Long): Unit = synchronized(lock) {
        if (c.closed) return
        // Below 2 there's nothing older to speak; above 3, the sender falls back to ours (it has our Version by now).
        c.version = theirs.coerceIn(2, PROTOCOL_VERSION.toLong()).toInt()
        if (c.version >= 3 && !c.introduced) {
            c.introduced = true
            c.send(INITIAL, Codec.initialJson(name, appName, appVersion, playing), fallback = Codec.initialJson(name, appName, appVersion, null))
            c.send(PLAYBACK_UPDATE, Codec.playbackJson(playback, c.version, now()))
            volume?.let { c.send(VOLUME_UPDATE, Codec.volumeJson(it, now())) }
        }
        sendersChanged()
    }

    /** Holds [lock]. Version 3 senders hear what plays now, whoever started it; a manifest too big to echo is left out. */
    private fun sendPlayUpdate() {
        val now = now()
        val small = playing?.takeIf { it.content != null }?.copy(content = null)
        for (c in connections.toList()) {
            if (c.version >= 3) c.send(PLAY_UPDATE, Codec.playUpdateJson(playing, now), fallback = small?.let { Codec.playUpdateJson(it, now) })
        }
    }

    /** Holds [lock]. */
    private fun sendersChanged() {
        val list = connections.map { it.sender() }
        emit { onSendersChanged(list) }
    }

    private inline fun event(c: Connection, crossinline e: Listener.() -> Unit) = synchronized(lock) {
        if (!c.closed) emit { e() }
    }

    private fun emit(event: Listener.() -> Unit) {
        val e = events ?: return
        try { e.execute { listener.event() } } catch (_: RejectedExecutionException) {}
    }

    private fun closed(c: Connection) = synchronized(lock) {
        if (connections.remove(c)) sendersChanged()
    }

    private fun now() = System.currentTimeMillis()

    /**
     * One sender. A reader thread parses its packets; a writer thread drains [queue], so a sender that stops reading
     * never blocks the caller (its queue fills and it's dropped instead).
     */
    private inner class Connection(private val socket: Socket, val id: Int) {
        private val queue = LinkedBlockingQueue<ByteArray>(MAX_QUEUED)
        @Volatile var closed = false
        // Guarded by lock.
        var version = 2 // what senders that never send Version speak
        var introduced = false
        var displayName: String? = null
        var appName: String? = null
        var appVersion: String? = null
        val events = HashSet<Int>()
        val keysDown = HashSet<String>()
        val keysUp = HashSet<String>()

        fun sender() = Sender(id, socket.inetAddress.hostAddress ?: "", version, displayName, appName, appVersion)

        fun start() {
            try {
                socket.keepAlive = true
                socket.tcpNoDelay = true
            } catch (_: IOException) {}
            Thread({ read() }, "urlcast-read-$id").apply { isDaemon = true }.start()
            Thread({ write() }, "urlcast-write-$id").apply { isDaemon = true }.start()
        }

        /**
         * Queues a packet; [fallback] goes instead when [body] is too big for one. Never blocks: a full queue drops the
         * sender, which removes it from [connections], so callers loop over a copy.
         */
        fun send(opcode: Int, body: JSONObject?, fallback: JSONObject? = null) {
            if (closed) return
            val packet = frame(opcode, body) ?: fallback?.let { frame(opcode, it) } ?: return
            if (!queue.offer(packet)) close()
        }

        fun subscribe(on: Boolean, type: Int, keys: Set<String>) {
            when (type) {
                3 -> if (on) keysDown += keys else keysDown -= keys
                4 -> if (on) keysUp += keys else keysUp -= keys
                else -> if (on) events += type else events -= type
            }
        }

        private fun read() {
            try {
                val input = DataInputStream(socket.getInputStream())
                val header = ByteArray(HEADER)
                while (true) {
                    input.readFully(header)
                    val size = ByteBuffer.wrap(header, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
                    if (size < 1 || size > MAX_PACKET) return // no room for the opcode, or past the limit: not FCast
                    val body = ByteArray((size - 1).toInt())
                    input.readFully(body)
                    onPacket(this, header[4].toInt() and 0xff, body)
                }
            } catch (_: EOFException) {
            } catch (_: IOException) {
            } finally {
                close()
            }
        }

        private fun write() {
            try {
                val out = socket.getOutputStream()
                while (!closed) {
                    val packet = queue.poll(1, TimeUnit.SECONDS) ?: continue
                    out.write(packet)
                    out.flush()
                }
            } catch (_: IOException) {
            } catch (_: InterruptedException) {
            } finally {
                close()
            }
        }

        fun close() {
            if (closed) return
            closed = true
            try { socket.close() } catch (_: IOException) {}
            closed(this)
        }
    }

    /** The protocol's constants: its port, mDNS service type and limits. */
    public companion object {
        /** The port senders connect to. */
        public const val PORT: Int = 46899

        /** The mDNS service type to announce the receiver under. */
        public const val SERVICE_TYPE: String = "_fcast._tcp"

        /** The newest protocol version this receiver speaks. */
        public const val PROTOCOL_VERSION: Int = 3

        internal const val HEADER = 5

        /** The size field's limit, opcode included, before version 4 (the protocol's own `LEGACY_MAX_BODY`). */
        internal const val MAX_PACKET = 32_000
        internal const val MAX_QUEUED = 64

        internal const val PLAY = 1
        internal const val PAUSE = 2
        internal const val RESUME = 3
        internal const val STOP = 4
        internal const val SEEK = 5
        internal const val PLAYBACK_UPDATE = 6
        internal const val VOLUME_UPDATE = 7
        internal const val SET_VOLUME = 8
        internal const val PLAYBACK_ERROR = 9
        internal const val SET_SPEED = 10
        internal const val VERSION = 11
        internal const val PING = 12
        internal const val PONG = 13
        internal const val INITIAL = 14
        internal const val PLAY_UPDATE = 15
        internal const val SET_PLAYLIST_ITEM = 16
        internal const val SUBSCRIBE_EVENT = 17
        internal const val UNSUBSCRIBE_EVENT = 18
        internal const val EVENT = 19

        /** A packet: the size (opcode and body) as a little-endian uint32, the opcode, the UTF-8 JSON body. */
        internal fun frame(opcode: Int, body: JSONObject?): ByteArray? {
            val bytes = body?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
            if (bytes.size + 1 > MAX_PACKET) return null
            return ByteBuffer.allocate(HEADER + bytes.size).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(bytes.size + 1).put(opcode.toByte()).put(bytes).array()
        }
    }
}
