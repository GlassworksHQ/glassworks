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
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Relays camera streams, ranges and responses of unknown length without using the shared body budget.
 * [VitroIslandServer] has already checked Home Assistant's origin and the final path after any redirects.
 */
internal class IslandProxyStream {
    private val slots = Semaphore(MAX_STREAMS)
    private val active = Collections.newSetFromMap(ConcurrentHashMap<Active, Boolean>())

    private inner class Active(private val conn: HttpURLConnection) {
        @Volatile var closed = false
        @Volatile var downstream: OutputStream? = null
        private val disconnected = AtomicBoolean(false)

        fun closeClient() {
            closed = true
            // Wake the watcher and any blocked write. Never wait for an upstream read on the UI thread.
            runCatching { downstream?.close() }
        }

        fun abort() {
            closed = true
            if (disconnected.compareAndSet(false, true)) runCatching { conn.disconnect() }
        }

        fun finish() {
            abort()
            if (active.remove(this)) slots.release()
        }
    }

    /** Aborts every live proxied stream (sign-out, server switch, or [VitroIslandServer.stop]). */
    fun closeAll() {
        for (s in active) s.closeClient()
    }

    /**
     * Hands an open upstream [conn] to an [HttpResponse.Upgrade] thread.
     * Ownership of [conn] transfers here: it is disconnected on rejection, abandonment, client close,
     * sign-out, server stop, or upstream EOF. Read timeouts do not end a slow but alive stream.
     */
    fun stream(
        conn: HttpURLConnection,
        code: Int,
        headers: MutableMap<String, String>,
        sessionValid: () -> Boolean,
    ): HttpResponse {
        if (!slots.tryAcquire()) {
            runCatching { conn.disconnect() }
            return HttpResponse.text(503, HttpServer.reason(503))
        }
        val entry = Active(conn)
        active += entry
        headers["Referrer-Policy"] = "same-origin"
        headers["connection"] = "close"
        return HttpResponse(
            code,
            headers,
            ByteArray(0),
            HttpResponse.Upgrade(idleMs = 0, abandoned = { entry.finish() }) { clientIn, clientOut ->
                try {
                    entry.downstream = clientOut
                    if (entry.closed || !sessionValid()) return@Upgrade
                    // The HTTP server closes the socket when this upgrade returns, also waking this reader.
                    Thread({
                        try {
                            while (!entry.closed && clientIn.read() >= 0) {}
                        } catch (_: IOException) {
                        } finally {
                            entry.abort()
                        }
                    }, "vitro-stream-watch").apply { isDaemon = true; start() }
                    val upstream = conn.inputStream
                    val buf = ByteArray(16 * 1024)
                    while (!entry.closed) {
                        val n = try {
                            upstream.read(buf)
                        } catch (_: SocketTimeoutException) {
                            if (entry.closed || !sessionValid()) break
                            continue
                        }
                        if (n < 0 || entry.closed || !sessionValid()) break
                        clientOut.write(buf, 0, n)
                        clientOut.flush()
                    }
                } finally {
                    entry.finish()
                }
            },
        )
    }

    companion object {
        /** Concurrent streams allowed through the island proxy. The next request receives 503. */
        const val MAX_STREAMS = 8

        /** A stale If-Range can yield the entire file (200), even for a tiny requested range. */
        fun shouldStream(req: HttpRequest, code: Int, conn: HttpURLConnection, headers: MutableMap<String, String>): Boolean {
            if (req.method != "GET" || (code != 200 && code != 206)) return false
            val length = conn.getHeaderField("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }
            val mjpeg = conn.contentType?.substringBefore(';')?.trim().equals("multipart/x-mixed-replace", ignoreCase = true)
            if (length != null && code != 206 && "range" !in req.headers && !mjpeg) return false
            if (length != null) headers["Content-Length"] = length.toString()
            return true
        }

        fun applyRequestHeaders(req: HttpRequest, conn: HttpURLConnection) {
            req.headers["content-type"]?.let { conn.setRequestProperty("Content-Type", it) }
            req.headers["accept"]?.let { conn.setRequestProperty("Accept", it) }
            req.headers["x-requested-with"]?.let { conn.setRequestProperty("X-Requested-With", it) }
            if (req.method == "GET" || req.method == "HEAD") {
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
