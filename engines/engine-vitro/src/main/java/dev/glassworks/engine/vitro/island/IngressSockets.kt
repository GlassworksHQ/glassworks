/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.island

import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.WebSocketStreams
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.CopyOnWriteArraySet
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket

/**
 * WebSockets through HA's ingress, for the ingress origin ([IslandIngressServer], #1923): an add-on's socket (Scrypted's
 * engine.io) opened to Home Assistant with the same handshake, then its frames passed both ways untouched. The caller
 * has checked who asks (the page's origin) and what (an ingress path, written plainly); this opens it at Home
 * Assistant's own scheme, host and port, with the page's `ingress_session` cookie and nothing else: no other cookie,
 * no token, no Origin.
 */
internal class IngressSockets(private val log: (String) -> Unit) {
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
            up.soTimeout = 0 // the page's end has the idle deadline; HA's keeps its own
            val answer = mutableMapOf("Upgrade" to "websocket", "Connection" to "Upgrade", "Sec-WebSocket-Accept" to WebSocketStreams.accept(key))
            chosen?.let { answer["Sec-WebSocket-Protocol"] = it }
            return HttpResponse(101, answer, ByteArray(0), HttpResponse.Upgrade(IDLE_MS) { i, o -> pump(up, upIn, upOut, i, o) })
        } catch (e: IOException) {
            up.close()
            return HttpResponse.text(502, "Proxy error: ${e.message}")
        }
    }

    /** Frames both ways until either end closes; then both close. */
    private fun pump(up: Socket, upIn: InputStream, upOut: OutputStream, pageIn: InputStream, pageOut: OutputStream) {
        open += up
        val down = Thread({
            try { copy(upIn, pageOut) } catch (_: IOException) {
            } finally {
                runCatching { up.close() }
                runCatching { pageOut.close() }
            }
        }, "vitro-ingress-socket").apply { isDaemon = true; start() }
        try {
            copy(pageIn, upOut)
        } catch (_: IOException) {
        } finally {
            runCatching { up.close() }
            open -= up
            down.join(1_000)
        }
    }

    private fun copy(from: InputStream, to: OutputStream) {
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = from.read(buf)
            if (n < 0) return
            to.write(buf, 0, n)
            to.flush()
        }
    }

    /** A socket to Home Assistant, its TLS checked as HttpsURLConnection checks it (the app's trust, the host name). */
    private fun connect(home: URL): Socket {
        val https = home.protocol.equals("https", ignoreCase = true)
        val host = home.host.removePrefix("[").removeSuffix("]")
        val port = if (home.port > 0) home.port else if (https) 443 else 80
        val raw = Socket().apply {
            soTimeout = HANDSHAKE_TIMEOUT_MS
            connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        }
        if (!https) return raw
        val tls = try {
            (HttpsURLConnection.getDefaultSSLSocketFactory().createSocket(raw, host, port, true) as SSLSocket).apply { startHandshake() }
        } catch (e: IOException) {
            raw.close()
            throw e
        }
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, tls.session)) {
            tls.close()
            throw IOException("Home Assistant's certificate isn't for its address")
        }
        return tls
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

        /** A socket whose page sends nothing (not even a pong) for this long ends: engine.io pongs every 25 s. */
        internal const val IDLE_MS = 300_000

        /** At most this many at once, on threads of their own: past it a socket is refused (503) and engine.io polls. */
        internal const val MAX_SOCKETS = 16

        /** `Sec-WebSocket-Protocol`: tokens, comma-separated. */
        private val TOKENS = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+(\\s*,\\s*[!#$%&'*+.^_`|~0-9A-Za-z-]+)*")
    }
}
