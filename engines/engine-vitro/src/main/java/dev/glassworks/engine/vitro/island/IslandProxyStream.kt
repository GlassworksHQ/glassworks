/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.island

import dev.glassworks.web.HttpRequest
import dev.glassworks.web.HttpResponse
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams live `multipart/x-mixed-replace` responses (MJPEG cameras) and forwards `Range`/`If-Range`
 * headers for [VitroIslandServer] without buffering endless bodies in memory.
 */
internal class IslandProxyStream(private val maxStreams: Int = MAX_STREAMS) {
    private val slots = Semaphore(maxStreams)
    private val active = ConcurrentHashMap.newKeySet<Active>()

    private inner class Active(private val conn: HttpURLConnection) {
        @Volatile var closed = false
        private val released = AtomicBoolean(false)

        fun abort() {
            closed = true
            runCatching { conn.disconnect() }
        }

        fun finish() {
            abort()
            active.remove(this)
            if (released.compareAndSet(false, true)) slots.release()
        }
    }

    /** Aborts every live proxied stream (sign-out, server switch, or [VitroIslandServer.stop]). */
    fun closeAll() {
        for (s in active.toList()) s.abort()
    }

    /**
     * Hands an open upstream 200 `multipart/x-mixed-replace` [conn] to an [HttpResponse.Upgrade] thread.
     * Ownership of [conn] transfers here: it is disconnected on rejection, abandonment, client close,
     * sign-out, server stop, or upstream EOF. Read timeouts do not end a slow but alive stream.
     */
    fun stream(
        conn: HttpURLConnection,
        contentType: String,
        sessionValid: () -> Boolean,
    ): HttpResponse {
        if (!slots.tryAcquire()) {
            runCatching { conn.disconnect() }
            return HttpResponse.text(503, "Too many streams")
        }
        val entry = Active(conn)
        active += entry
        val headers = linkedMapOf(
            "Content-Type" to contentType,
            "Cache-Control" to "no-store",
            "Referrer-Policy" to "same-origin",
            "Connection" to "close",
        )
        return HttpResponse(
            200,
            headers,
            ByteArray(0),
            HttpResponse.Upgrade(idleMs = 0, abandoned = { entry.finish() }) { clientIn, clientOut ->
                try {
                    if (entry.closed || !sessionValid()) return@Upgrade
                    val watch = Thread({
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
                    watch.interrupt()
                } finally {
                    entry.finish()
                }
            },
        )
    }

    companion object {
        /** Concurrent live MJPEG streams allowed through the island proxy; additional requests receive 503. */
        const val MAX_STREAMS = 8

        fun isMjpeg(contentType: String?): Boolean =
            contentType?.substringBefore(';')?.trim().equals("multipart/x-mixed-replace", ignoreCase = true)

        fun applyRequestHeaders(req: HttpRequest, conn: HttpURLConnection) {
            req.headers["content-type"]?.let { conn.setRequestProperty("Content-Type", it) }
            req.headers["accept"]?.let { conn.setRequestProperty("Accept", it) }
            req.headers["x-requested-with"]?.let { conn.setRequestProperty("X-Requested-With", it) }
            if (req.method == "GET" || req.method == "HEAD") {
                req.headers["range"]?.let { conn.setRequestProperty("Range", it) }
                req.headers["if-range"]?.let { conn.setRequestProperty("If-Range", it) }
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
