package dev.glassworks.sendspin

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * A minimal RFC 6455 WebSocket client, blocking, for `ws://` (Sendspin uses plain ws; Noise protects the
 * payloads) and `wss://` (such as Home Assistant's websocket API). It handles fragmented messages,
 * ping/pong and close, and masks every client frame. It sends no `Origin` header and negotiates no
 * extension. [receive] returns whole messages with the [System.nanoTime] at which the last byte was read
 * (Sendspin spec "Receive timestamps"). Open one with [connect].
 */
public class WsClient private constructor(
    private val socket: Socket,
    private val input: InputStream,
    /** The TCP socket under [socket] (the same one for `ws://`); [abort] closes this one. */
    private val tcp: Socket,
) {

    /** One whole message: [text] (UTF-8 in [data]) or binary, read completely at [receivedNanos] ([System.nanoTime]). */
    public class Message(
        /** A text message; else binary. */
        public val text: Boolean,
        /** The payload. */
        public val data: ByteArray,
        /** When its last byte was read, in [System.nanoTime]. */
        public val receivedNanos: Long,
    )

    /**
     * A message [receive] gave up on: longer than [limit] bytes. [resumable] says whether the connection is still in
     * step: [receive] read past the whole message ([skipOversizeUpTo]), and the next [receive] returns the next one.
     * Otherwise the stream stopped inside it, and the connection must be closed.
     */
    public class MessageTooLargeException(
        /** The message's length in bytes: all of it when [resumable], else as far as the frame that went over announced. */
        public val size: Long,
        /** [maxMessageBytes] when it came. */
        public val limit: Long,
        /** Its first bytes, up to 256: enough to tell which message it was (a request's id, say). */
        public val prefix: ByteArray,
        /** True when the whole message was read past and the connection can carry on. */
        public val resumable: Boolean,
        /**
         * Its last bytes, up to 64, when [resumable] (else empty): for a message that names itself at its end, as Home
         * Assistant's live events do (`…,"id":12}`).
         */
        public val suffix: ByteArray,
    ) : IOException("WebSocket message too large: $size bytes, over $limit")

    /**
     * The longest message [receive] returns, in bytes: 4 MiB unless set. A longer one throws
     * [MessageTooLargeException] and is never held in memory. Control frames (ping, pong, close) aren't messages: they
     * may carry up to 125 bytes whatever this is (RFC 6455 §5.5). Set it before the first [receive]; from 0 to
     * `Int.MAX_VALUE - 8`, the most one array holds, else [IllegalArgumentException].
     */
    public var maxMessageBytes: Long = MAX_MESSAGE
        set(value) {
            require(value in 0..MAX_ARRAY_BYTES) { "maxMessageBytes must be within 0..$MAX_ARRAY_BYTES: $value" }
            field = value
        }

    /**
     * How long a message over [maxMessageBytes] may be for [receive] to read past it, without keeping it, and leave the
     * connection in step ([MessageTooLargeException.resumable]). 0, the default, gives up on such a message at once.
     * Set it before the first [receive]; not negative, else [IllegalArgumentException].
     */
    public var skipOversizeUpTo: Long = 0
        set(value) {
            require(value >= 0) { "skipOversizeUpTo must not be negative: $value" }
            field = value
        }

    private val out = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)
    private val writeLock = Any()
    private val rng = SecureRandom()
    /** True once either side closed the connection, or [abort] dropped it. */
    @Volatile public var closed: Boolean = false; private set

    /** Sends one complete text message. Throws [IOException] once [closed]. Safe from any thread. */
    public fun sendText(s: String): Unit = sendFrame(0x1, s.toByteArray(Charsets.UTF_8))

    /** Sends one complete binary message. Throws [IOException] once [closed]. Safe from any thread. */
    public fun sendBinary(b: ByteArray): Unit = sendFrame(0x2, b)

    private fun sendFrame(opcode: Int, payload: ByteArray) {
        synchronized(writeLock) {
            if (closed) throw IOException("WebSocket closed")
            val n = payload.size
            out.write(0x80 or opcode)
            when {
                n < 126 -> out.write(0x80 or n)
                n < 65536 -> { out.write(0x80 or 126); out.write(n ushr 8); out.write(n and 0xFF) }
                else -> { out.write(0x80 or 127); for (i in 7 downTo 0) out.write(((n.toLong() ushr (8 * i)) and 0xFF).toInt()) }
            }
            val mask = ByteArray(4).also { rng.nextBytes(it) }
            out.write(mask)
            val masked = ByteArray(n)
            for (i in 0 until n) masked[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            out.write(masked)
            out.flush()
        }
    }

    /**
     * Blocks for the next whole text or binary message, or returns null when the server closed the
     * connection. Answers pings on the way. Throws [IOException] on a protocol error or the read timeout, and
     * [MessageTooLargeException] for a message over [maxMessageBytes]. From one thread at a time.
     *
     * A message in one frame (as most servers send them) is returned in the array it was read into, with no copy.
     */
    public fun receive(): Message? {
        var msgOpcode = -1
        // The message's one frame so far, or its frames once there are more; the prefix of one being read past.
        var single: ByteArray? = null
        var frames: ByteArrayOutputStream? = null
        var dropping: ByteArray? = null
        var tail: Tail? = null
        var size = 0L
        while (true) {
            val b0 = input.read()
            if (b0 < 0) { closed = true; return null }
            val b1 = readByte()
            val fin = b0 and 0x80 != 0
            if (b0 and 0x70 != 0) throw IOException("WebSocket RSV bits set (no extension negotiated)")
            val opcode = b0 and 0x0F
            if (b1 and 0x80 != 0) throw IOException("masked server frame")
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = ((readByte() shl 8) or readByte()).toLong()
            else if (len == 127L) { len = 0; repeat(8) { len = (len shl 8) or readByte().toLong() } }
            if (len < 0) throw IOException("WebSocket frame too large: $len")
            when (opcode) {
                0x8, 0x9, 0xA -> {
                    // Their own bound, not the message limit: a ping is answered whatever that is.
                    if (len > MAX_CONTROL_PAYLOAD) throw IOException("WebSocket control frame too long: $len")
                    val payload = readFully(len.toInt())
                    if (opcode == 0x8) { // close: echo and stop
                        try { sendFrame(0x8, payload.copyOfRange(0, minOf(2, payload.size))) } catch (_: IOException) {}
                        closed = true
                        return null
                    }
                    if (opcode == 0x9) try { sendFrame(0xA, payload) } catch (_: IOException) {}
                    continue
                }
                0x0 -> if (msgOpcode < 0) throw IOException("continuation without start")
                0x1, 0x2 -> {
                    if (msgOpcode >= 0) throw IOException("new message inside a fragmented one")
                    msgOpcode = opcode
                }
                else -> throw IOException("unknown WebSocket opcode $opcode")
            }
            // A continuation may announce up to Long.MAX_VALUE bytes. One that takes the message's length past
            // Long.MAX_VALUE is too large whatever the limits are, skipOversizeUpTo = Long.MAX_VALUE included: refused
            // here, at once, rather than as a negative total (an array of a negative size) or a saturated one (equal to
            // that limit, so read past for ever). Its first bytes are what was held, or the prefix kept for the message.
            if (len > Long.MAX_VALUE - size) {
                val held = dropping ?: (single ?: frames?.toByteArray() ?: ByteArray(0)).let { it.copyOf(minOf(it.size, PREFIX_BYTES)) }
                throw MessageTooLargeException(Long.MAX_VALUE, maxMessageBytes, held, false, ByteArray(0))
            }
            val total = size + len
            when {
                dropping != null -> {
                    if (total > skipOversizeUpTo) throw MessageTooLargeException(total, maxMessageBytes, dropping, false, ByteArray(0))
                    skip(len, tail)
                }
                total > maxMessageBytes -> {
                    // Over the limit: never held. Its first bytes say which message it was; the rest is read past, or
                    // the connection gives up on it at once.
                    val sofar = single ?: frames?.toByteArray() ?: ByteArray(0)
                    single = null
                    frames = null
                    val keep = minOf(PREFIX_BYTES.toLong(), total).toInt()
                    val head = sofar.copyOf(keep)
                    if (total > skipOversizeUpTo) {
                        throw MessageTooLargeException(total, maxMessageBytes, head.copyOf(minOf(sofar.size, keep)), false, ByteArray(0))
                    }
                    val fromFrame = keep - minOf(sofar.size, keep)
                    readFully(head, keep - fromFrame, fromFrame)
                    // Its last bytes too, from what was held, what was just read and what is read past.
                    val end = Tail().also { it.add(sofar, 0, sofar.size); it.add(head, keep - fromFrame, fromFrame) }
                    skip(len - fromFrame, end)
                    tail = end
                    dropping = head
                }
                single == null && frames == null -> single = readFully(len.toInt())
                else -> {
                    val all = frames ?: ByteArrayOutputStream().also { it.write(single!!) }
                    single = null
                    all.write(readFully(len.toInt()))
                    frames = all
                }
            }
            size = total
            if (fin) {
                dropping?.let { throw MessageTooLargeException(size, maxMessageBytes, it, true, tail?.bytes() ?: ByteArray(0)) }
                return Message(msgOpcode == 0x1, single ?: frames?.toByteArray() ?: ByteArray(0), System.nanoTime())
            }
        }
    }

    /**
     * Drops the connection at once, without a close frame and without the write lock: this unblocks
     * a write that is stuck (the socket has no write timeout). It closes the TCP socket, not the TLS
     * wrapper, so no TLS close runs on the caller's thread (which may be the main thread).
     */
    public fun abort() {
        closed = true
        try { tcp.close() } catch (_: Exception) {}
    }

    /** Sends a close frame with [code] (best effort) and closes the socket. */
    public fun close(code: Int = 1000) {
        if (!closed) {
            try { sendFrame(0x8, byteArrayOf((code ushr 8).toByte(), code.toByte())) } catch (_: IOException) {}
        }
        closed = true
        try { socket.close() } catch (_: IOException) {}
    }

    private fun readByte(): Int {
        val b = input.read()
        if (b < 0) throw EOFException("WebSocket closed mid-frame")
        return b
    }

    private fun readFully(n: Int): ByteArray = ByteArray(n).also { readFully(it, 0, n) }

    private fun readFully(b: ByteArray, from: Int, n: Int) {
        var off = from
        while (off < from + n) {
            val r = input.read(b, off, from + n - off)
            if (r < 0) throw EOFException("WebSocket closed mid-frame")
            off += r
        }
    }

    /** Reads [n] bytes and drops them, a buffer at a time, keeping the last of them in [tail]. */
    private fun skip(n: Long, tail: Tail?) {
        if (n <= 0) return
        val scratch = ByteArray(minOf(n, 64L * 1024).toInt())
        var left = n
        while (left > 0) {
            val r = input.read(scratch, 0, minOf(left, scratch.size.toLong()).toInt())
            if (r < 0) throw EOFException("WebSocket closed mid-frame")
            tail?.add(scratch, 0, r)
            left -= r
        }
    }

    /** The last [SUFFIX_BYTES] bytes of what is [add]ed: a ring. */
    private class Tail {
        private val ring = ByteArray(SUFFIX_BYTES)
        private var written = 0L

        fun add(b: ByteArray, off: Int, len: Int) {
            for (i in maxOf(off, off + len - SUFFIX_BYTES) until off + len) ring[(written++ % SUFFIX_BYTES).toInt()] = b[i]
        }

        fun bytes(): ByteArray {
            val n = minOf(written, SUFFIX_BYTES.toLong()).toInt()
            return ByteArray(n) { j -> ring[((written - n + j) % SUFFIX_BYTES).toInt()] }
        }
    }

    /** Opens connections. */
    public companion object {
        /** Sendspin messages are ≤ 64 KiB per Noise frame; generous cap for one WebSocket message. */
        internal const val MAX_MESSAGE = 4L * 1024 * 1024

        /** How much of a message over the limit [MessageTooLargeException.prefix] keeps. */
        internal const val PREFIX_BYTES = 256

        /** How much of its end [MessageTooLargeException.suffix] keeps. */
        internal const val SUFFIX_BYTES = 64

        /** The longest payload of a control frame (RFC 6455 §5.5). */
        internal const val MAX_CONTROL_PAYLOAD = 125L

        /** The longest message one array holds: what [maxMessageBytes] may be set to. */
        internal const val MAX_ARRAY_BYTES = Int.MAX_VALUE - 8L

        /**
         * Opens `ws://host:port/path` (or `wss://`, TLS with the system's trusted CAs and hostname
         * check) and completes the upgrade. [readTimeoutMs] then bounds each read in [receive]. Blocks:
         * not on the main thread. Throws [IOException] when it can't connect or the server refuses.
         */
        @Throws(IOException::class)
        public fun connect(url: String, connectTimeoutMs: Int = 5_000, readTimeoutMs: Int = 30_000): WsClient =
            connect(url, connectTimeoutMs, readTimeoutMs) { host, port, timeoutMs ->
                Socket().apply {
                    try { connect(InetSocketAddress(host, port), timeoutMs) } catch (e: IOException) { close(); throw e }
                }
            }

        /**
         * As [connect], with the TCP connection from [openSocket]: given the URL's host, its port and
         * [connectTimeoutMs], it returns a connected socket or throws [IOException]. The app passes one that
         * tries every address the host resolves to, as a browser does.
         */
        @Throws(IOException::class)
        public fun connect(
            url: String,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
            openSocket: (host: String, port: Int, timeoutMs: Int) -> Socket,
        ): WsClient = connect(url, connectTimeoutMs, readTimeoutMs, null, openSocket)

        /**
         * As [connect] with [openSocket], and `wss://` with sockets from [tls]: for an app that trusts more than an old
         * Android's own CA store does. Null, as without it: the system's (`SSLSocketFactory.getDefault()`). The
         * certificate has to be for the URL's host either way.
         */
        @Throws(IOException::class)
        public fun connect(
            url: String,
            connectTimeoutMs: Int,
            readTimeoutMs: Int,
            tls: SSLSocketFactory?,
            openSocket: (host: String, port: Int, timeoutMs: Int) -> Socket,
        ): WsClient {
            val uri = URI(url)
            val secure = when (uri.scheme) {
                "ws" -> false
                "wss" -> true
                else -> throw IOException("only ws:// and wss:// are supported: $url")
            }
            val host = uri.host?.removeSurrounding("[", "]") ?: throw IOException("no host in $url")
            val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
            val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val plain = try { openSocket(host, port, connectTimeoutMs) } catch (e: RuntimeException) { throw IOException(e.message, e) }
            var s: Socket = plain
            try {
                plain.tcpNoDelay = true
                if (secure) {
                    val ssl = (tls ?: SSLSocketFactory.getDefault() as SSLSocketFactory)
                        .createSocket(plain, host, port, true) as SSLSocket
                    s = ssl
                    if (Compat.hasEndpointIdentification) ssl.sslParameters = ssl.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
                    ssl.soTimeout = connectTimeoutMs
                    ssl.startHandshake()
                    // Android 7.0's handshake gives a factory's own trust manager no host name to check, unless it's an extended one.
                    if ((tls != null || !Compat.hasEndpointIdentification) && !HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
                        throw IOException("certificate doesn't match $host")
                    }
                }
                s.soTimeout = readTimeoutMs
                val input = BufferedInputStream(s.getInputStream(), 64 * 1024)
                val key = Base64.encode(ByteArray(16).also { SecureRandom().nextBytes(it) })
                val hostHeader = if (host.contains(':')) "[$host]" else host
                val req = "GET $path HTTP/1.1\r\n" +
                    "Host: $hostHeader:$port\r\n" +
                    "Upgrade: websocket\r\n" +
                    "Connection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\n" +
                    "Sec-WebSocket-Version: 13\r\n\r\n"
                s.getOutputStream().apply { write(req.toByteArray(Charsets.US_ASCII)); flush() }
                val status = readLine(input)
                if (!status.startsWith("HTTP/1.1 101")) throw IOException("WebSocket upgrade refused: $status")
                var accept: String? = null
                while (true) {
                    val line = readLine(input)
                    if (line.isEmpty()) break
                    val i = line.indexOf(':')
                    if (i > 0 && line.substring(0, i).trim().equals("Sec-WebSocket-Accept", true)) accept = line.substring(i + 1).trim()
                }
                val expected = Base64.encode(
                    MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())
                )
                if (accept != expected) throw IOException("bad Sec-WebSocket-Accept")
                return WsClient(s, input, plain)
            } catch (e: Exception) {
                try { s.close() } catch (_: IOException) {}
                try { plain.close() } catch (_: IOException) {}
                throw if (e is IOException) e else IOException(e.message, e)
            }
        }

        private fun readLine(input: InputStream): String {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) throw EOFException("connection closed during upgrade")
                if (c == '\n'.code) break
                if (c != '\r'.code) sb.append(c.toChar())
                if (sb.length > 8192) throw IOException("header line too long")
            }
            return sb.toString()
        }
    }
}
