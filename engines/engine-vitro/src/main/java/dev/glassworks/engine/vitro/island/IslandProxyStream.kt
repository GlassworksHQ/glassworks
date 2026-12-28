/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.island

import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import dev.glassworks.web.HttpServer
import java.io.IOException
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One request keeps the same generation across redirects and token renewal. A camera reserves its slot
 * before asking HA for a feed. Other requests only need a slot if HA actually responds with a stream.
 */
internal class IslandProxyStream {
    private val active = LinkedHashSet<Request>()
    private var generation = 0L

    @Synchronized fun request() = Request(generation)

    /** Invalidate requests still waiting for headers, including those not known to be streams yet. */
    fun closeAll() {
        val closing = synchronized(this) {
            generation++
            active.toList().also { active.clear() }
        }
        closing.forEach { it.closeClient() }
    }

    inner class Request(private val started: Long) {
        @Volatile private var closed = false
        @Volatile private var downstream: OutputStream? = null
        var streaming = false
            private set

        fun reserve(): HttpResponse? = synchronized(this@IslandProxyStream) {
            when {
                started != generation -> HttpResponse.text(401, HttpServer.reason(401))
                this in active -> null
                active.size >= MAX_STREAMS -> HttpResponse.text(503, HttpServer.reason(503))
                else -> { active.add(this); null }
            }
        }

        /** A redirect, a refusal, or a camera that answered with a still image needs no slot afterwards. */
        fun releaseIfUnused() {
            if (!streaming) release()
        }

        private fun release() = synchronized(this@IslandProxyStream) { active.remove(this) }

        fun closeClient() {
            closed = true
            // Wake the watcher and any blocked write. Never wait for an upstream read on the UI thread.
            runCatching { downstream?.close() }
        }

        fun stream(
            conn: HttpURLConnection,
            code: Int,
            headers: MutableMap<String, String>,
            sessionValid: () -> Boolean,
        ): HttpResponse {
            reserve()?.let { return it }
            val disconnected = AtomicBoolean(false)
            fun abort() {
                closed = true
                if (disconnected.compareAndSet(false, true)) runCatching { conn.disconnect() }
            }
            fun finish() {
                abort()
                release()
            }
            headers["Referrer-Policy"] = "same-origin"
            headers["connection"] = "close"
            val maxTimeouts = if (isMjpeg(headers["Content-Type"])) 20 else 2
            streaming = true
            val transfer = HttpResponse.Upgrade(idleMs = 0, abandoned = ::finish) { clientIn, clientOut ->
                try {
                    downstream = clientOut
                    if (closed || !sessionValid()) return@Upgrade
                    // A browser can go away even while HA is silent. The HTTP server closes the client socket
                    // on return from this upgrade, also waking this reader after a normal upstream EOF.
                    Thread({
                        try {
                            while (!closed && clientIn.read() >= 0) {}
                        } catch (_: IOException) {
                        } finally {
                            abort()
                        }
                    }, "vitro-stream-watch").apply { isDaemon = true; start() }
                    relay(conn, clientOut, maxTimeouts, sessionValid)
                } finally {
                    finish()
                }
            }
            return HttpResponse(code, headers, ByteArray(0), transfer)
        }

        /** At the normal 15 s read timeout, allow 5 min between camera frames and 30 s for other media.
         * Only waiting on HA counts. Backpressure from a paused player never advances this counter. */
        private fun relay(conn: HttpURLConnection, out: OutputStream, maxTimeouts: Int, sessionValid: () -> Boolean) {
            val upstream = conn.inputStream
            val buf = ByteArray(16 * 1024)
            var timeouts = 0
            while (!closed) {
                val n = try {
                    upstream.read(buf)
                } catch (_: SocketTimeoutException) {
                    if (++timeouts >= maxTimeouts || !sessionValid()) return
                    continue
                }
                if (n < 0 || closed || !sessionValid()) return
                timeouts = 0
                out.write(buf, 0, n)
                out.flush()
            }
        }
    }

    companion object {
        /** Concurrent streams allowed through the island proxy. The next request receives 503. */
        private const val MAX_STREAMS = 8

        private fun isMjpeg(type: String?) =
            type?.substringBefore(';')?.trim().equals("multipart/x-mixed-replace", ignoreCase = true)

        /** Android removes Content-Length on transparent gzip. Only live or large media and ranges
         * need a slot. A stale If-Range can yield the entire file (200), even for a tiny request. */
        fun shouldStream(req: HttpRequest, code: Int, conn: HttpURLConnection, headers: MutableMap<String, String>): Boolean {
            if (req.method != "GET" || (code != 200 && code != 206)) return false
            val length = conn.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }
            val type = headers["Content-Type"].orEmpty().trim().lowercase()
            val media = type.startsWith("audio/") || type.startsWith("video/")
            val largeMedia = media && (length == null || length > VitroIslandServer.MAX_PROXY_BODY)
            if (code != 206 && "range" !in req.headers && !isMjpeg(type) && !largeMedia) return false
            if (length != null) headers["Content-Length"] = length.toString()
            return true
        }

        fun applyRequestHeaders(req: HttpRequest, conn: HttpURLConnection) {
            req.headers["content-type"]?.let { conn.setRequestProperty("Content-Type", it) }
            req.headers["accept"]?.let { conn.setRequestProperty("Accept", it) }
            req.headers["x-requested-with"]?.let { conn.setRequestProperty("X-Requested-With", it) }
            if (req.method == "GET") {
                req.headers["range"]?.let { range ->
                    conn.setRequestProperty("range", range)
                    req.headers["if-range"]?.let { conn.setRequestProperty("If-Range", it) }
                }
            }
        }

        fun copyRangeHeaders(conn: HttpURLConnection, into: MutableMap<String, String>) {
            conn.getHeaderField("Content-Range")?.let { into["Content-Range"] = it }
            conn.getHeaderField("Accept-Ranges")?.let { into["Accept-Ranges"] = it }
        }

        fun guessMime(path: String): String = when {
            path.endsWith(".js", ignoreCase = true) || path.endsWith(".mjs", ignoreCase = true) -> "application/javascript; charset=utf-8"
            path.endsWith(".css", ignoreCase = true) -> "text/css; charset=utf-8"
            path.endsWith(".svg", ignoreCase = true) -> "image/svg+xml"
            path.endsWith(".png", ignoreCase = true) -> "image/png"
            path.endsWith(".jpg", ignoreCase = true) || path.endsWith(".jpeg", ignoreCase = true) -> "image/jpeg"
            path.endsWith(".webp", ignoreCase = true) -> "image/webp"
            path.endsWith(".json", ignoreCase = true) -> "application/json; charset=utf-8"
            else -> "application/octet-stream"
        }
    }
}
