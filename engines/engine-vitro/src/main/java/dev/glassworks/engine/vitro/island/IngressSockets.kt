/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.island

import dev.glassworks.net.HappyEyeballs
import dev.glassworks.platform.Platform
import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.WebSocketStreams
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * WebSockets through HA's ingress, for the ingress origin ([IslandIngressServer], #1923): an add-on's socket (Scrypted's
 * engine.io) opened to Home Assistant with the same handshake, then its frames passed both ways untouched. The caller
 * has checked who asks (the page's origin) and what (an ingress path, written plainly); this opens it at Home
 * Assistant's own scheme, host and port ([home], the configured origin, checked by [IslandIngressServer.haHome]), with
 * the page's `ingress_session` cookie and nothing else: no other cookie, no token, no Origin.
 *
 * Over TLS as the app's own WebSocket to Home Assistant goes (sendspin's WsClient, HaWsTransport): the connection from
 * [HappyEyeballs], HttpsURLConnection's socket factory (the app's trust, [dev.glassworks.platform.HttpsTrust]'s roots
 * with the system's and the user's CAs), the host name checked in the handshake where Android can (API 24) and by the
 * default HostnameVerifier after it in any case. Plain `ws` only to a Home Assistant configured as plain `http`.
 */
internal class IngressSockets(
    private val log: (String) -> Unit,
    private val idleMs: Long = IDLE_MS,
    private val connector: (host: String, port: Int, timeoutMs: Int) -> Socket = HappyEyeballs()::connect,
    private val tlsFactory: () -> SSLSocketFactory = HttpsURLConnection::getDefaultSSLSocketFactory,
    private val verifier: () -> HostnameVerifier = HttpsURLConnection::getDefaultHostnameVerifier,
) {
    /** Home Assistant's ends of the open sockets, closed by [closeAll]. */
    private val open = CopyOnWriteArraySet<Socket>()

    fun closeAll() {
        open.forEach { runCatching { it.close() } }
        open.clear()
    }

    /**
     * Answers the handshake [req] (its [key]) by opening [file] (an ingress path and its query) on [home], Home
     * Assistant's origin, with the session [cookie]: a 101 that tunnels, or HA's own refusal.
     */
    fun open(req: HttpRequest, key: String, home: URL, file: String, cookie: String): HttpResponse {
        val protocols = req.headers["sec-websocket-protocol"]?.trim()?.takeIf { it.isNotEmpty() }
        if (protocols != null && !TOKENS.matches(protocols)) return HttpResponse.text(400, "Bad request")
        val up = try { connect(home) } catch (e: IOException) {
            return HttpResponse.text(502, "Proxy error: ${e.message}")
        }
        try {
            val head = StringBuilder("GET $file HTTP/1.1\r\nHost: ${hostHeader(home)}\r\n")
                .append("Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n")
                .append("Cookie: ingress_session=").append(cookie).append("\r\n")
            protocols?.let { head.append("Sec-WebSocket-Protocol: ").append(it).append("\r\n") }
            val upOut = up.getOutputStream()
            upOut.write(head.append("\r\n").toString().toByteArray(Charsets.ISO_8859_1))
            upOut.flush()
            val upIn = BufferedInputStream(up.getInputStream())
            val (status, headers) = readHead(upIn)
            if (status != 101) {
                up.close()
                return HttpResponse.text(if (status in 400..499) status else 502, "Home Assistant refused the socket")
            }
            // HA's answer to this very key, and a protocol the page offered: anything else isn't this socket.
            val chosen = headers["sec-websocket-protocol"]
            if (headers["sec-websocket-accept"] != WebSocketStreams.accept(key) ||
                (chosen != null && protocols?.split(',')?.map { it.trim() }?.contains(chosen) != true)
            ) {
                up.close()
                return HttpResponse.text(502, "Proxy error: not a WebSocket answer")
            }
            up.soTimeout = 0 // the idle deadline is the pump's, on traffic either way
            val answer = mutableMapOf("Upgrade" to "websocket", "Connection" to "Upgrade", "Sec-WebSocket-Accept" to WebSocketStreams.accept(key))
            chosen?.let { answer["Sec-WebSocket-Protocol"] = it }
            // No read deadline on the page's end (0): a camera's stream only comes down. A socket the server doesn't
            // hand over after all (no thread free, the 101 not written) closes HA's end at once.
            val upgrade = HttpResponse.Upgrade(0, abandoned = { runCatching { up.close() } }) { i, o -> pump(up, upIn, upOut, i, o) }
            return HttpResponse(101, answer, ByteArray(0), upgrade)
        } catch (e: IOException) {
            up.close()
            return HttpResponse.text(502, "Proxy error: ${e.message}")
        }
    }

    /**
     * Frames both ways until either end closes, or nothing has passed either way for [idleMs]; then both close. A
     * stream that only comes down (a camera's) stays open while it flows.
     */
    private fun pump(up: Socket, upIn: InputStream, upOut: OutputStream, pageIn: InputStream, pageOut: OutputStream) {
        open += up
        val last = AtomicLong(System.nanoTime())
        val over = AtomicBoolean(false)
        fun end() {
            over.set(true)
            runCatching { up.close() }
            runCatching { pageOut.close() }
            runCatching { pageIn.close() }
        }
        val down = Thread({
            try { copy(upIn, pageOut, last) } catch (_: IOException) {
            } finally { end() }
        }, "vitro-ingress-socket").apply { isDaemon = true; start() }
        val watch = Thread({
            try {
                while (!over.get()) {
                    Thread.sleep((idleMs / 4).coerceAtLeast(10))
                    if (System.nanoTime() - last.get() > idleMs * 1_000_000) {
                        log("ingress: a socket idle both ways closed")
                        end()
                    }
                }
            } catch (_: InterruptedException) {
            }
        }, "vitro-ingress-idle").apply { isDaemon = true; start() }
        try {
            copy(pageIn, upOut, last)
        } catch (_: IOException) {
        } finally {
            end()
            open -= up
            watch.interrupt()
            down.join(1_000)
        }
    }

    private fun copy(from: InputStream, to: OutputStream, last: AtomicLong) {
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = from.read(buf)
            if (n < 0) return
            last.set(System.nanoTime())
            to.write(buf, 0, n)
            to.flush()
        }
    }

    /**
     * A socket to Home Assistant: [home]'s own host and port, TLS when it is `https` (the only other scheme
     * [IslandIngressServer.haHome] lets through is `http`), its certificate checked for that host before anything is
     * sent.
     */
    private fun connect(home: URL): Socket {
        val https = home.protocol == "https"
        val host = home.host.removePrefix("[").removeSuffix("]")
        val port = if (home.port > 0) home.port else if (https) 443 else 80
        val raw = connector(host, port, CONNECT_TIMEOUT_MS).apply { soTimeout = HANDSHAKE_TIMEOUT_MS }
        if (!https) return raw
        try {
            val tls = tlsFactory().createSocket(raw, host, port, true) as SSLSocket
            if (Platform.hasEndpointIdentification) tls.sslParameters = tls.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
            tls.soTimeout = HANDSHAKE_TIMEOUT_MS
            tls.startHandshake()
            if (!verifier().verify(host, tls.session)) {
                tls.close()
                throw IOException("Home Assistant's certificate isn't for its address")
            }
            return tls
        } catch (e: IOException) {
            raw.close()
            throw e
        }
    }

    private fun hostHeader(home: URL): String = if (home.port > 0) "${home.host}:${home.port}" else home.host

    /** HA's answer line and headers (lowercase names), up to the blank line. */
    private fun readHead(input: InputStream): Pair<Int, Map<String, String>> {
        val bytes = ByteArrayOutputStream()
        var last4 = 0
        while (last4 != END_OF_HEAD) {
            val c = input.read()
            if (c < 0) throw IOException("Home Assistant closed the socket")
            bytes.write(c)
            if (bytes.size() > MAX_HEAD) throw IOException("answer too large")
            last4 = (last4 shl 8) or c
        }
        val lines = String(bytes.toByteArray(), Charsets.ISO_8859_1).split("\r\n")
        val status = lines.first().split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("not an HTTP answer")
        val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        return status to headers
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 8_000
        private const val HANDSHAKE_TIMEOUT_MS = 15_000
        private const val MAX_HEAD = 16 * 1024
        private const val END_OF_HEAD = 0x0d0a0d0a

        /** A socket that carries nothing either way for this long ends: engine.io pings every 25 s. */
        internal const val IDLE_MS = 300_000L

        /** At most this many at once, on threads of their own: past it a socket is refused (503) and engine.io polls. */
        internal const val MAX_SOCKETS = 16

        /** `Sec-WebSocket-Protocol`: tokens, comma-separated. */
        private val TOKENS = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+(\\s*,\\s*[!#$%&'*+.^_`|~0-9A-Za-z-]+)*")
    }
}
