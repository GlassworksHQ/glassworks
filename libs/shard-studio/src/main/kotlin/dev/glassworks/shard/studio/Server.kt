/* SPDX-License-Identifier: MIT */

package dev.glassworks.shard.studio

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Studio's page and its API, for this computer only: it listens on 127.0.0.1, answers only requests addressed to it by
 * that name (a page elsewhere can't reach it through a name of its own), and takes a POST only with a header another
 * site's page can't send without asking.
 */
internal class Server(port: Int, private val handle: (Request) -> Response) : AutoCloseable {
    class Request(val method: String, val path: String, val query: Map<String, String>, val body: ByteArray)
    class Response(val type: String, val body: ByteArray, val status: String = "200 OK") {
        constructor(json: Any) : this("application/json", json.toString().toByteArray())
    }

    private val socket = bind(port)
    val url = "http://127.0.0.1:${socket.localPort}/"
    private val streams = CopyOnWriteArrayList<OutputStream>()

    /** Whether a page is open. */
    val watched: Boolean get() = streams.isNotEmpty()

    fun start() {
        thread(name = "studio-http", isDaemon = true) {
            while (!socket.isClosed) {
                val s = try { socket.accept() } catch (_: IOException) { break }
                thread(name = "studio-request", isDaemon = true) { runCatching { serve(s) }.onFailure { runCatching { s.close() } } }
            }
        }
    }

    /** Tells every open page that [event] happened. */
    fun tell(event: String, data: String = "") {
        val bytes = "event: $event\ndata: $data\n\n".toByteArray()
        for (out in streams) try {
            synchronized(out) { out.write(bytes); out.flush() }
        } catch (_: IOException) {
            closeStream(out)
        }
    }

    private fun closeStream(out: OutputStream) {
        streams -= out
        try { out.close() } catch (_: IOException) {}
    }

    override fun close() {
        socket.close()
        streams.forEach(::closeStream)
    }

    private fun serve(s: Socket) {
        s.soTimeout = 10_000
        val input = BufferedInputStream(s.getInputStream())
        val (method, target) = (line(input) ?: return s.close()).split(' ').also { if (it.size < 2) return s.close() }
        val headers = HashMap<String, String>()
        while (true) {
            val h = line(input)?.takeIf { it.isNotEmpty() } ?: break
            headers[h.substringBefore(':').lowercase()] = h.substringAfter(':').trim()
        }
        val out = s.getOutputStream()
        val port = socket.localPort
        if (headers["host"] !in setOf("127.0.0.1:$port", "localhost:$port")) return answer(s, text("403 Forbidden", "Studio answers only this computer."))
        if (method == "POST" && headers["x-shard-studio"] == null) return answer(s, text("403 Forbidden", "Send the header X-Shard-Studio: 1."))
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY) return answer(s, text("413 Content Too Large", "Too large."))
        val body = ByteArray(length)
        var read = 0
        while (read < length) read += input.read(body, read, length - read).also { if (it < 0) return s.close() }
        if (target.substringBefore('?') == "/events") {
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\n\r\nevent: hello\ndata:\n\n".toByteArray())
            out.flush()
            streams += out
            if (socket.isClosed) closeStream(out) // Shutdown raced the handshake.
            return
        }
        val query = target.substringAfter('?', "").split('&').filter { '=' in it }
            .associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        answer(s, try {
            handle(Request(method, target.substringBefore('?'), query, body))
        } catch (e: IllegalArgumentException) {
            text("400 Bad Request", e.message ?: "That isn't something Studio takes.")
        } catch (e: org.json.JSONException) {
            text("400 Bad Request", e.message ?: "That isn't the JSON Studio takes.")
        })
    }

    private fun text(status: String, message: String) = Response("text/plain; charset=utf-8", (message + "\n").toByteArray(), status)

    private fun answer(s: Socket, r: Response) = s.use {
        val head = "HTTP/1.1 ${r.status}\r\nContent-Type: ${r.type}\r\nContent-Length: ${r.body.size}\r\nCache-Control: no-store\r\n$OWN_PAGE\r\nConnection: close\r\n\r\n"
        it.getOutputStream().run { write(head.toByteArray()); write(r.body); flush() }
    }

    private fun line(input: InputStream): String? {
        val b = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return b.toString().ifEmpty { null }
            if (c == '\n'.code) return b.toString().trimEnd('\r')
            if (b.length > 8192) throw IOException("a header too long")
            b.append(c.toChar())
        }
    }

    private companion object {
        const val MAX_BODY = 4 * 1024 * 1024

        /** No other site's page may show Studio in a frame, where a click meant for that page would land here. */
        const val OWN_PAGE = "X-Frame-Options: DENY\r\nContent-Security-Policy: frame-ancestors 'none'\r\nCross-Origin-Resource-Policy: same-origin\r\nX-Content-Type-Options: nosniff"

        /** [port], or the next free one after it: two shards can be open at once. */
        fun bind(port: Int): ServerSocket {
            for (p in port until port + 20) runCatching { return ServerSocket(p, 50, InetAddress.getByName("127.0.0.1")) }
            return ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        }
    }
}
