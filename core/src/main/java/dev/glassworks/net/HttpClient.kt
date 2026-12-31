/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.net

import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.ProtocolException
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket

/**
 * One HTTP/1.1 request per connection, over a socket from [connector], for the app's own calls to Home Assistant.
 * HttpURLConnection picks the address itself and tries them one at a time, each with the whole connect timeout;
 * this connects as a browser does ([HappyEyeballs]). `https://` uses HttpsURLConnection's default socket factory
 * and hostname verifier, as HttpURLConnection would ([dev.glassworks.platform.HttpsTrust] installs its roots
 * there). No redirects, no compression, no proxy. Pure JVM.
 */
class HttpClient(
    private val connector: SocketConnector = HappyEyeballs(),
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 10_000,
) {
    /** [body] holds at most the `maxBytes` the request asked for; [tooLarge] says there was more. */
    class Response(val status: Int, private val headers: Map<String, String>, val body: ByteArray, val tooLarge: Boolean) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    /**
     * Throws [IOException] when Home Assistant can't be reached, a [ProtocolException] when the answer isn't HTTP. Blocking. The body is read
     * only when [bodyIf] accepts the status; else the answer has an empty one and the connection closes. [withinMs]: the
     * whole answer has to be there by then, however it trickles in; 0 is no such limit.
     */
    @Throws(IOException::class)
    fun request(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        maxBytes: Int = 64 * 1024,
        bodyIf: (status: Int) -> Boolean = { true },
        withinMs: Int = 0,
        beforeSend: (() -> Unit)? = null,
    ): Response {
        val end = System.nanoTime() + withinMs * 1_000_000L
        val uri = try { URI(url) } catch (e: URISyntaxException) { throw IOException("not a URL: ${e.message}") }
        val tls = when (uri.scheme?.lowercase()) {
            "http" -> false
            "https" -> true
            else -> throw IOException("only http:// and https:// are supported")
        }
        val host = uri.host?.removeSurrounding("[", "]") ?: throw IOException("no host in the URL")
        val port = if (uri.port > 0) uri.port else if (tls) 443 else 80
        val lines = (headers.entries.map { it.key to it.value } + listOfNotNull(body?.let { "Content-Length" to it.size.toString() }))
        if (lines.any { (k, v) -> k.any { it == '\r' || it == '\n' || it == ':' } || v.any { it == '\r' || it == '\n' } }) {
            throw IOException("a header holds a line break")
        }
        fun timeout(limit: Int) = if (withinMs > 0) remaining(end, limit) else limit
        val plain = connector.connect(host, port, timeout(connectTimeoutMs))
        var socket: Socket = plain
        // A TLS handshake can take multiple reads. Even a peer that keeps each one short must
        // release the worker by the deadline. Closing the underlying TCP socket unblocks TLS.
        val stop = if (withinMs > 0 && tls) deadlines.schedule({
            runCatching { plain.close() }
        }, end - System.nanoTime(), TimeUnit.NANOSECONDS) else null
        try {
            if (tls) socket = tls(plain, host, port, timeout(connectTimeoutMs))
            socket.soTimeout = timeout(readTimeoutMs)
            val hostHeader = (if (host.contains(':')) "[$host]" else host) + (if (uri.port > 0) ":${uri.port}" else "")
            val target = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
            val head = StringBuilder("$method $target HTTP/1.1\r\nHost: $hostHeader\r\nConnection: close\r\n")
            if (lines.none { it.first.equals("Accept-Encoding", ignoreCase = true) }) head.append("Accept-Encoding: identity\r\n")
            for ((k, v) in lines) head.append(k).append(": ").append(v).append("\r\n")
            head.append("\r\n")
            beforeSend?.invoke()
            if (withinMs > 0) remaining(end, readTimeoutMs)
            socket.getOutputStream().apply {
                write(head.toString().toByteArray(Charsets.UTF_8))
                if (body != null) write(body)
                flush()
            }
            val answer = socket.getInputStream()
            return read(BufferedInputStream(if (withinMs > 0) Timed(answer, socket, readTimeoutMs, end) else answer), method, maxBytes, bodyIf)
        } finally {
            stop?.cancel(false)
            runCatching { socket.close() }
            runCatching { plain.close() }
        }
    }

    private fun tls(plain: Socket, host: String, port: Int, timeoutMs: Int): Socket {
        val ssl = HttpsURLConnection.getDefaultSSLSocketFactory().createSocket(plain, host, port, true) as SSLSocket
        ssl.soTimeout = timeoutMs
        ssl.startHandshake()
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.session)) {
            throw SSLPeerUnverifiedException("the certificate doesn't match $host")
        }
        return ssl
    }

    private companion object {
        private val deadlines by lazy {
            ScheduledThreadPoolExecutor(1) { work -> Thread(work, "http-deadline").apply { isDaemon = true } }
                .apply { removeOnCancelPolicy = true }
        }

        private fun remaining(end: Long, limit: Int): Int {
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) throw SocketTimeoutException("the request took too long")
            return minOf(left, limit.toLong()).toInt()
        }

        /** All of an answer's heads together, 1xx ones included; HA's are well under 2 KiB. */
        const val MAX_HEAD = 64 * 1024

        fun read(input: InputStream, method: String, maxBytes: Int, bodyIf: (Int) -> Boolean): Response {
            var status: Int
            var headBytes = 0
            fun next(): String = line(input).also {
                headBytes += it.length + 2
                if (headBytes > MAX_HEAD) throw ProtocolException("the answer's head is too long")
            }
            val headers = HashMap<String, String>()
            do {
                status = next().split(' ').getOrNull(1)?.toIntOrNull() ?: throw ProtocolException("not an HTTP answer")
                headers.clear()
                while (true) {
                    val l = next()
                    if (l.isEmpty()) break
                    val i = l.indexOf(':')
                    if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                }
            } while (status in 100..199)
            val noBody = method == "HEAD" || status == 204 || status == 304 || !bodyIf(status)
            val bodyInput = when {
                noBody -> ByteArrayInputStream(ByteArray(0))
                headers["transfer-encoding"]?.lowercase()?.contains("chunked") == true -> Chunked(input)
                else -> headers["content-length"]?.toLongOrNull()?.let { Limited(input, it) } ?: input
            }
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(16 * 1024)
            var tooLarge = false
            while (true) {
                val n = bodyInput.read(chunk)
                if (n < 0) break
                if (buf.size() + n > maxBytes) { buf.write(chunk, 0, maxBytes - buf.size()); tooLarge = true; break }
                buf.write(chunk, 0, n)
            }
            return Response(status, headers, buf.toByteArray(), tooLarge)
        }

        fun line(input: InputStream): String {
            val sb = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) throw EOFException("the connection closed mid-answer")
                if (c == '\n'.code) return sb.toString()
                if (c != '\r'.code) sb.append(c.toChar())
                if (sb.length > 16 * 1024) throw ProtocolException("a header line is too long")
            }
        }
    }

    /** [input] until [end], in System.nanoTime. */
    private class Timed(private val input: InputStream, private val socket: Socket, private val readMs: Int, private val end: Long) : InputStream() {
        private fun hurry() {
            socket.soTimeout = remaining(end, readMs)
        }

        override fun read(): Int { hurry(); return input.read() }
        override fun read(b: ByteArray, off: Int, len: Int): Int { hurry(); return input.read(b, off, len) }
    }

    /** The first [length] bytes of [input]; ending sooner is an error. */
    private class Limited(private val input: InputStream, private var length: Long) : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (length <= 0) return -1
            val n = input.read(b, off, minOf(len.toLong(), length).toInt())
            if (n < 0) throw EOFException("the connection closed mid-body")
            length -= n
            return n
        }
    }

    /** A `Transfer-Encoding: chunked` body, decoded. */
    private class Chunked(private val input: InputStream) : InputStream() {
        private var left = 0L
        private var done = false

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xff }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (done) return -1
            if (left == 0L) {
                left = line(input).substringBefore(';').trim().toLongOrNull(16)?.takeIf { it >= 0 } ?: throw ProtocolException("bad chunk size")
                if (left == 0L) {
                    while (line(input).isNotEmpty()) Unit
                    done = true
                    return -1
                }
            }
            val n = input.read(b, off, minOf(len.toLong(), left).toInt())
            if (n < 0) throw EOFException("the connection closed mid-chunk")
            left -= n
            if (left == 0L) line(input)
            return n
        }
    }
}
